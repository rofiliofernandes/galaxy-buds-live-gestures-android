package dev.budsgestures

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.SystemClock
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/**
 * Holds the Buds' settings channel (RFCOMM / SPP) and streams head tracking.
 * Runs its own background thread; reconnects automatically.
 */
@SuppressLint("MissingPermission")
class BudsLink(private val ctx: Context, private val listener: Listener) {

    interface Listener {
        fun onQuaternion(q: FloatArray)
        fun onWearChanged()
        fun onTouchAndHold(side: String)
    }

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val adapter: BluetoothAdapter? =
        (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    @Volatile private var a2dp: BluetoothProfile? = null
    @Volatile private var running = false
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var lastGrvMs = 0L
    @Volatile private var lastPlacement = -1
    private var thread: Thread? = null
    private var samples = 0
    private var rateStartMs = 0L

    fun start() {
        if (running) return
        running = true
        adapter?.getProfileProxy(ctx, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { a2dp = proxy }
            override fun onServiceDisconnected(profile: Int) { a2dp = null }
        }, BluetoothProfile.A2DP)
        thread = Thread({ loop() }, "BudsLink").also { it.start() }
    }

    fun stop() {
        running = false
        closeSocket()
        thread?.interrupt()
        a2dp?.let { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
        a2dp = null
    }

    /** Sets touch & hold on both buds: Other (for hang-up) or noise control. */
    fun setTouchAndHoldOther(enable: Boolean): Boolean =
        (if (enable) send(BudsProtocol.encode(BudsProtocol.SET_TOUCHPAD_OPTION, BudsProtocol.TOUCH_OTHER_L, BudsProtocol.TOUCH_OTHER_R))
        else send(BudsProtocol.encode(BudsProtocol.SET_TOUCHPAD_OPTION, BudsProtocol.TOUCH_ANC, BudsProtocol.TOUCH_ANC)))
            .also { if (it) { AppState.holdIsOther = enable; AppState.changed() } }

    /** Locks or unlocks all touch controls on the buds. */
    fun setTouchpadLock(lock: Boolean): Boolean {
        val ok = send(BudsProtocol.encode(BudsProtocol.LOCK_TOUCHPAD, if (lock) 1 else 0))
        if (ok) { AppState.touchLocked = lock; AppState.changed() }
        return ok
    }

    val isConnected get() = socket?.isConnected == true

    // ------------------------------------------------------------------

    private fun connectedBuds(): BluetoothDevice? {
        val devices = (a2dp as? BluetoothA2dp)?.connectedDevices ?: return null
        return devices.firstOrNull { (it.name ?: "").contains("Buds", ignoreCase = true) }
    }

    private fun loop() {
        while (running) {
            try {
                if (adapter?.isEnabled != true) { status("Bluetooth is off"); sleep(3000); continue }
                val device = connectedBuds()
                if (device == null) { status("Waiting for Galaxy Buds to connect…"); sleep(3000); continue }
                session(device)
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                AppState.log("Connection error: ${e.message}")
                status("Connection error – see Activity")
            }
            closeSocket()
            if (running) sleep(4000)
        }
    }

    private fun session(device: BluetoothDevice) {
        AppState.deviceName = device.name ?: device.address
        status("Connecting to ${AppState.deviceName}…")
        val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
        try {
            s.connect()
        } catch (e: IOException) {
            try { s.close() } catch (_: IOException) {}
            status("Can't open the Buds' settings channel")
            AppState.log("Couldn't connect to ${AppState.deviceName}: ${e.message}. " +
                "If Galaxy Wearable is connected to these Buds, disable its Buds plugin.")
            return
        }
        socket = s
        out = s.outputStream
        status("Connected to ${AppState.deviceName}")
        AppState.log("Connected to ${AppState.deviceName}")

        send(BudsProtocol.encode(BudsProtocol.MANAGER_INFO, 1, 1, 34))
        attachSensor()

        val keepAlive = Thread({
            try {
                while (running && socket === s) {
                    Thread.sleep(2000)
                    send(BudsProtocol.encode(BudsProtocol.SPATIAL_AUDIO_CONTROL, BudsProtocol.SPATIAL_KEEPALIVE))
                    if (SystemClock.elapsedRealtime() - lastGrvMs > 3000) attachSensor()
                }
            } catch (_: InterruptedException) {}
        }, "BudsKeepAlive").also { it.start() }

        val decoder = BudsProtocol.Decoder()
        val input = s.inputStream
        val buf = ByteArray(1024)
        try {
            while (running) {
                val n = input.read(buf)
                if (n < 0) break
                for (m in decoder.feed(buf, n)) handle(m)
            }
        } catch (e: IOException) {
            if (running) AppState.log("Buds disconnected")
        } finally {
            keepAlive.interrupt()
            AppState.samplesPerSec = 0.0
        }
    }

    private fun attachSensor() {
        send(BudsProtocol.encode(BudsProtocol.SET_SPATIAL_AUDIO, 1))
        send(BudsProtocol.encode(BudsProtocol.SPATIAL_AUDIO_CONTROL, BudsProtocol.SPATIAL_ATTACH))
    }

    private fun handle(m: BudsProtocol.Message) {
        when (m.id) {
            BudsProtocol.SPATIAL_AUDIO_DATA -> {
                if (m.payload.isEmpty()) return
                when (m.payload[0].toInt() and 0xFF) {
                    BudsProtocol.DATA_GRV -> BudsProtocol.parseGrv(m.payload)?.let {
                        lastGrvMs = SystemClock.elapsedRealtime()
                        countSample()
                        listener.onQuaternion(it)
                    }
                    BudsProtocol.DATA_WEAR_ON, BudsProtocol.DATA_WEAR_OFF -> listener.onWearChanged()
                }
            }
            BudsProtocol.SET_TOUCHPAD_OTHER_OPTION -> {
                val b = if (m.payload.isNotEmpty()) m.payload[0].toInt() and 0xFF else 0
                listener.onTouchAndHold(if (b == BudsProtocol.TOUCH_OTHER_L) "left" else "right")
            }
            BudsProtocol.STATUS_UPDATED -> if (m.payload.size >= 7) {
                battery(m.payload[1], m.payload[2], m.payload[6])
                val placement = m.payload[5].toInt() and 0xFF
                if (lastPlacement != -1 && placement != lastPlacement) listener.onWearChanged()
                lastPlacement = placement
            }
            BudsProtocol.TOUCH_UPDATED -> if (m.payload.isNotEmpty()) {
                AppState.touchLocked = m.payload[0].toInt() != 0
                AppState.changed()
            }
            BudsProtocol.EXTENDED_STATUS_UPDATED -> if (m.payload.size >= 8) {
                battery(m.payload[2], m.payload[3], m.payload[7])
                lastPlacement = m.payload[6].toInt() and 0xFF
                if (m.payload.size >= 12) {   // Buds Live layout: [10] touch lock, [11] hold option L|R
                    AppState.touchLocked = m.payload[10].toInt() != 0
                    val left = (m.payload[11].toInt() and 0xF0) shr 4
                    AppState.holdIsOther = left == BudsProtocol.TOUCH_OTHER_L || left == BudsProtocol.TOUCH_OTHER_R
                }
                send(BudsProtocol.encode(BudsProtocol.MANAGER_INFO, 1, 1, 34))
            }
        }
    }

    private fun battery(l: Byte, r: Byte, case: Byte) {
        AppState.battery = "L ${l.toInt() and 0xFF}%  ·  R ${r.toInt() and 0xFF}%  ·  Case ${case.toInt() and 0xFF}%"
        AppState.changed()
    }

    private fun countSample() {
        val now = SystemClock.elapsedRealtime()
        if (rateStartMs == 0L) rateStartMs = now
        samples++
        if (now - rateStartMs >= 2000) {
            AppState.samplesPerSec = samples * 1000.0 / (now - rateStartMs)
            samples = 0
            rateStartMs = now
        }
    }

    @Synchronized
    private fun send(bytes: ByteArray): Boolean = try {
        out?.write(bytes); out?.flush(); out != null
    } catch (e: IOException) { false }

    private fun closeSocket() {
        val wasConnected = socket != null
        try { socket?.close() } catch (_: IOException) {}
        socket = null
        out = null
        lastPlacement = -1
        AppState.touchLocked = null
        AppState.holdIsOther = null
        // Keep a more specific message (e.g. "Can't open the Buds' settings channel") if we never connected.
        if (running && wasConnected) status("Disconnected")
    }

    private fun status(s: String) {
        if (AppState.connection != s) { AppState.connection = s; AppState.changed() }
    }

    private fun sleep(ms: Long) = Thread.sleep(ms)
}
