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
        /** The buds reported a touch (message 45) – the bud may have moved in the ear. */
        fun onTouchSignal()
        /** The buds' settings (touch options etc.) have been read after connecting. */
        fun onBudsSettings()
        /** A single / double / triple tap on a bud. */
        fun onTap(left: Boolean, count: Int)
        /** A finger still held on a bud (about every second). */
        fun onHoldTick(left: Boolean) {}
    }

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val adapter: BluetoothAdapter? =
        (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    @Volatile private var a2dp: BluetoothProfile? = null
    @Volatile private var headset: BluetoothProfile? = null
    private var loggedWaiting = false
    private var waitingSince = 0L
    @Volatile private var running = false
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var lastGrvMs = 0L
    @Volatile private var lastPlacement = -1
    private var thread: Thread? = null
    private var samples = 0
    private var attempt = 0
    @Volatile private var connectedAt = 0L
    @Volatile private var handshakeDone = false
    private val received = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    private var lastAppsReport = 0L
    @Volatile private var lastDetailsMs = 0L
    private var rateStartMs = 0L

    fun start() {
        if (running) return
        running = true
        adapter?.getProfileProxy(ctx, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { a2dp = proxy }
            override fun onServiceDisconnected(profile: Int) { a2dp = null }
        }, BluetoothProfile.A2DP)
        adapter?.getProfileProxy(ctx, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { headset = proxy }
            override fun onServiceDisconnected(profile: Int) { headset = null }
        }, BluetoothProfile.HEADSET)
        thread = Thread({ loop() }, "BudsLink").also { it.start() }
    }

    fun stop() {
        running = false
        closeSocket()
        thread?.interrupt()
        a2dp?.let { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
        a2dp = null
        headset?.let { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        headset = null
    }

    /** Milliseconds since the last head-tracking sample (very large if none yet). */
    val msSinceData: Long get() = if (!sensorWanted) 0L else SystemClock.elapsedRealtime() - lastGrvMs

    /** Sets touch & hold on both buds: Other (for hang-up) or noise control. */
    fun setTouchAndHoldOther(enable: Boolean): Boolean =
        if (enable) setTouchOptions(BudsProtocol.TOUCH_OTHER_L, BudsProtocol.TOUCH_OTHER_R)
        else setTouchOptions(BudsProtocol.TOUCH_ANC, BudsProtocol.TOUCH_ANC)

    /** Locks or unlocks all touch controls on the buds. */
    fun setTouchpadLock(lock: Boolean): Boolean {
        val ok = send(BudsProtocol.encode(BudsProtocol.LOCK_TOUCHPAD, if (lock) 1 else 0))
        if (ok) { AppState.touchLocked = lock; AppState.changed() }
        return ok
    }

    val isConnected get() = socket?.isConnected == true

    // ------------------------------------------------------------------ Galaxy Buds features

    private fun cmd(id: Int, vararg payload: Int): Boolean {
        val ok = send(BudsProtocol.encode(id, *payload))
        if (!ok) AppState.log("Couldn't send – buds not connected")
        return ok
    }

    fun setAnc(on: Boolean) = cmd(BudsProtocol.SET_NOISE_REDUCTION, if (on) 1 else 0).also { if (it) { Buds.anc = on; AppState.changed() } }
    fun setEqualizer(preset: Int) = cmd(BudsProtocol.EQUALIZER, preset).also { if (it) { Buds.equalizer = preset; AppState.changed() } }
    fun setStereoBalance(v: Int) = cmd(BudsProtocol.SET_HEARING_ENHANCEMENTS, v.coerceIn(0, 32)).also { if (it) { Buds.stereoBalance = v; AppState.changed() } }
    fun setRelieveAmbient(on: Boolean) = cmd(BudsProtocol.PASS_THROUGH, if (on) 1 else 0).also { if (it) { Buds.relieveAmbient = on; AppState.changed() } }
    fun setSeamless(on: Boolean) = cmd(BudsProtocol.SET_SEAMLESS_CONNECTION, if (on) 0 else 1).also { if (it) { Buds.seamless = on; AppState.changed() } }
    fun setCallPathControl(on: Boolean) = cmd(BudsProtocol.SET_CALL_PATH_CONTROL, if (on) 0 else 1).also { if (it) { Buds.callPathControl = on; AppState.changed() } }

    fun setTouchOptions(left: Int, right: Int) = cmd(BudsProtocol.SET_TOUCHPAD_OPTION, left, right).also {
        if (it) {
            Buds.touchL = left; Buds.touchR = right
            AppState.holdIsOther = left == BudsProtocol.TOUCH_OTHER_L
            AppState.changed()
        }
    }

    fun findStart() = cmd(BudsProtocol.FIND_MY_EARBUDS_START).also { if (it) { Buds.finding = true; AppState.log("Find my earbuds: playing sound"); AppState.changed() } }
    fun findStop() = cmd(BudsProtocol.FIND_MY_EARBUDS_STOP).also { Buds.finding = false; AppState.changed() }
    fun muteEarbuds(left: Boolean, right: Boolean) = cmd(BudsProtocol.MUTE_EARBUD, if (left) 1 else 0, if (right) 1 else 0)
        .also { if (it) { Buds.muteL = left; Buds.muteR = right; AppState.changed() } }

    fun requestVersions() = cmd(BudsProtocol.VERSION_INFO)

    /** Voltage & temperature, refreshed on status changes and every 12 s while the home screen is open. */
    fun requestBatteryDetails() {
        lastDetailsMs = SystemClock.elapsedRealtime()
        send(BudsProtocol.encode(BudsProtocol.DEBUG_GET_ALL_DATA))
    }
    fun selfTest() = cmd(BudsProtocol.SELF_TEST).also { if (it) AppState.log("Self test started…") }
    fun pairingMode() = cmd(BudsProtocol.PAIRING_MODE).also { if (it) AppState.log("Buds put into pairing mode") }
    fun factoryReset() = cmd(BudsProtocol.RESET).also { if (it) AppState.log("Factory reset sent to the buds") }

    // ------------------------------------------------------------------

    private fun connectedBuds(): BluetoothDevice? {
        // The music connection can drop while the call connection stays up (seen in a log:
        // the app waited for minutes while the buds were still connected), so check both.
        val devices = ((a2dp as? BluetoothA2dp)?.connectedDevices.orEmpty()) +
            ((headset as? android.bluetooth.BluetoothHeadset)?.connectedDevices.orEmpty())
        return devices.firstOrNull { (it.name ?: "").contains("Buds", ignoreCase = true) }
    }

    private fun loop() {
        while (running) {
            try {
                if (adapter?.isEnabled != true) { status("Bluetooth is off"); sleep(3000); continue }
                val device = connectedBuds()
                if (device == null) {
                    if (waitingSince == 0L) waitingSince = SystemClock.elapsedRealtime()
                    // (the first few seconds after starting are normal – Bluetooth takes a moment)
                    if (!loggedWaiting && SystemClock.elapsedRealtime() - waitingSince > 8000) {
                        loggedWaiting = true; AppState.log("Waiting for the buds to connect over Bluetooth…")
                    }
                    status("Waiting for Galaxy Buds to connect…"); sleep(3000); continue
                }
                loggedWaiting = false; waitingSince = 0L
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
        Buds.caseBattery = null; Buds.caseUpdatedAt = 0L   // may be from the other pair
        status("Connecting to ${AppState.deviceName}…")
        attempt++
        AppState.detail("Attempt $attempt: opening settings channel to ${AppState.deviceName} (${device.address})")
        val started = SystemClock.elapsedRealtime()
        val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
        try {
            s.connect()
        } catch (e: IOException) {
            try { s.close() } catch (_: IOException) {}
            status("Can't open the Buds' settings channel")
            AppState.log("Couldn't connect to ${AppState.deviceName}: ${e.message}")
            AppState.detail("Connect failed after ${SystemClock.elapsedRealtime() - started} ms: ${e.javaClass.simpleName}: ${e.message}")
            reportOtherBudsApps()
            return
        }
        socket = s
        out = s.outputStream
        connectedAt = SystemClock.elapsedRealtime()
        received.clear()
        Buds.connected = true
        status("Connected to ${AppState.deviceName}")
        AppState.log("Connected to ${AppState.deviceName}")
        AppState.detail("Channel open after ${connectedAt - started} ms; waiting for the buds' status message")
        // Like Galaxy Buds Client: introduce ourselves only after the buds send their status
        // (EXTENDED_STATUS_UPDATED). If no status arrives, fall back after a short delay.
        handshakeDone = false
        Thread({
            try {
                Thread.sleep(1500)
                if (socket === s && !handshakeDone) {
                    AppState.detail("No status from buds after 1.5 s – sending hello anyway")
                    handshake()
                }
            } catch (_: InterruptedException) {}
        }, "BudsHandshake").start()

        val keepAlive = Thread({
            try {
                while (running && socket === s) {
                    Thread.sleep(2000)
                    if (!handshakeDone) continue
                    if (sensorWanted) send(BudsProtocol.encode(BudsProtocol.SPATIAL_AUDIO_CONTROL, BudsProtocol.SPATIAL_KEEPALIVE))
                    if (AppState.homeVisible && SystemClock.elapsedRealtime() - lastDetailsMs > 12_000) requestBatteryDetails()
                    if (!sensorWanted) { noDataRetries = 0; continue }
                    if (SystemClock.elapsedRealtime() - lastGrvMs > 3000) {
                        noDataRetries++
                        // Every 5th try (~10 s) restart the sensor completely: after the buds
                        // reconnected, plain re-requests were ignored for minutes.
                        if (noDataRetries % 5 == 0) {
                            AppState.detail("Still no head-tracking data – restarting the buds' motion sensor")
                            restartSensor()
                        } else {
                            if (noDataRetries == 1) AppState.detail("No head-tracking data for 3 s – asking the buds again")
                            attachSensor()
                        }
                    } else noDataRetries = 0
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
            if (running) {
                val secs = (SystemClock.elapsedRealtime() - connectedAt) / 1000.0
                AppState.log("Buds disconnected")
                AppState.detail("Channel closed after %.1f s: %s: %s".format(secs, e.javaClass.simpleName, e.message))
                AppState.detail("Messages received this session: " + (if (received.isEmpty()) "none"
                    else received.entries.joinToString { "${msgName(it.key)}×${it.value}" }))
                if (secs < 3) reportOtherBudsApps()
            }
        } finally {
            keepAlive.interrupt()
            AppState.samplesPerSec = 0.0
        }
    }

    private fun handshake() {
        if (handshakeDone) return
        handshakeDone = true
        send(BudsProtocol.encode(BudsProtocol.MANAGER_INFO, 1, 1, 34))
        AppState.detail("Sent hello (MANAGER_INFO) and requested head tracking")
        attachSensor()
        requestBatteryDetails()
    }

    private var noDataRetries = 0

    /** The case only reports its battery while a bud is inside it, so remember the last
     *  reading per pair and show that (with its age) when the buds are out. */
    private fun syncCase() {
        val st = Settings(ctx); val dev = AppState.deviceName
        val c = Buds.caseBattery
        if (Buds.caseAvailableNow && c != null) st.setLastCase(dev, c, Buds.caseUpdatedAt)
        else if (c == null) st.lastCase(dev)?.let { (v, t) -> Buds.caseBattery = v; Buds.caseUpdatedAt = t }
    }

    /** 3D audio (the buds' 360 Audio switch) stays on: never turned off to save battery. */
    private val keep3d get() = Settings(ctx).audio3d

    private fun restartSensor() {
        send(BudsProtocol.encode(BudsProtocol.SPATIAL_AUDIO_CONTROL, BudsProtocol.SPATIAL_DETACH))
        if (!keep3d) send(BudsProtocol.encode(BudsProtocol.SET_SPATIAL_AUDIO, 0))
        try { Thread.sleep(600) } catch (_: InterruptedException) { return }
        attachSensor()
    }

    /** Whether the buds' motion sensor should stream. It costs battery (and Bluetooth traffic)
     *  all the time it runs, so it's only on while something can use it. */
    @Volatile var sensorWanted = true
        private set

    fun setSensorWanted(on: Boolean) {
        if (on == sensorWanted) return
        sensorWanted = on
        AppState.detail(if (on) "Head tracking on" else "Head tracking off – nothing needs it now (saves battery)")
        if (!handshakeDone) return
        Thread {
            if (on) { noDataRetries = 0; lastGrvMs = SystemClock.elapsedRealtime(); attachSensor() }
            else {
                send(BudsProtocol.encode(BudsProtocol.SPATIAL_AUDIO_CONTROL, BudsProtocol.SPATIAL_DETACH))
                if (!keep3d) send(BudsProtocol.encode(BudsProtocol.SET_SPATIAL_AUDIO, 0))
            }
        }.start()
    }

    /** Turn 3D audio on or off now (the setting), whether or not head tracking is running. */
    fun apply3dAudio() {
        if (!handshakeDone) return
        val on = keep3d || sensorWanted
        Thread { send(BudsProtocol.encode(BudsProtocol.SET_SPATIAL_AUDIO, if (on) 1 else 0)) }.start()
        AppState.detail("3D audio ${if (keep3d) "on (kept on)" else if (on) "on while head tracking runs" else "off"}")
    }

    private fun attachSensor() {
        if (!sensorWanted) { if (keep3d) send(BudsProtocol.encode(BudsProtocol.SET_SPATIAL_AUDIO, 1)); return }
        send(BudsProtocol.encode(BudsProtocol.SET_SPATIAL_AUDIO, 1))
        send(BudsProtocol.encode(BudsProtocol.SPATIAL_AUDIO_CONTROL, BudsProtocol.SPATIAL_ATTACH))
    }

    private var lastTouchMs = 0L

    private fun handle(m: BudsProtocol.Message) {
        val first = !received.containsKey(m.id)
        received[m.id] = (received[m.id] ?: 0) + 1
        if (first) AppState.detail("Received ${msgName(m.id)} (${m.payload.size} bytes)")
        // Touches on the buds (taps, double taps, holds) – not decoded yet; logged so they can be
        if (m.id == 45) {   // (84 and 85 aren't touches: they carry a running counter and arrive on their own)
            // Shown in the main log with millisecond gaps, so a tap test reveals which signals
            // a single tap, a double tap and a hold produce (they aren't documented anywhere).
            val now = SystemClock.elapsedRealtime()
            val gap = if (lastTouchMs == 0L || now - lastTouchMs > 5000) "first" else "+${now - lastTouchMs} ms"
            lastTouchMs = now
            AppState.detail("Touch signal ${m.id} ($gap): " + m.payload.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) })
            listener.onTouchSignal()
            BudsProtocol.parseTap(m.payload)?.let { listener.onTap(it.left, it.count) }
            BudsProtocol.parseHoldTick(m.payload)?.let { listener.onHoldTick(it) }
        }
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
                    BudsProtocol.DATA_SENSOR_STUCK -> AppState.log("The buds report their motion sensor is stuck")
                    else -> AppState.detail("Head-tracking event ${m.payload[0].toInt() and 0xFF}")
                }
            }
            BudsProtocol.SPATIAL_AUDIO_CONTROL -> when (m.payload.firstOrNull()?.toInt()?.and(0xFF)) {
                BudsProtocol.SPATIAL_ATTACH_OK -> AppState.detail("Buds started head tracking")
                BudsProtocol.SPATIAL_DETACH_OK -> AppState.detail("Buds stopped head tracking")
                else -> {}
            }
            BudsProtocol.SET_TOUCHPAD_OTHER_OPTION -> {
                val b = if (m.payload.isNotEmpty()) m.payload[0].toInt() and 0xFF else 0
                listener.onTouchAndHold(if (b == BudsProtocol.TOUCH_OTHER_L) "left" else "right")
            }
            BudsProtocol.STATUS_UPDATED -> BudsProtocol.parseStatus(m.payload)?.let {
                Buds.applyStatus(it)
                syncCase()
                requestBatteryDetails()
                val placement = m.payload[5].toInt() and 0xFF
                if (lastPlacement != -1 && placement != lastPlacement) listener.onWearChanged()
                lastPlacement = placement
                updateBatteryText()
            }
            BudsProtocol.TOUCH_UPDATED -> if (m.payload.isNotEmpty()) {
                AppState.touchLocked = m.payload[0].toInt() != 0
                AppState.changed()
            }
            BudsProtocol.EXTENDED_STATUS_UPDATED -> {
                BudsProtocol.parseExtendedStatus(m.payload)?.let { e ->
                    Buds.applyExtended(e)
                    syncCase()
                    lastPlacement = m.payload[6].toInt() and 0xFF
                    AppState.touchLocked = e.touchLocked
                    AppState.holdIsOther = e.touchL == BudsProtocol.TOUCH_OTHER_L || e.touchL == BudsProtocol.TOUCH_OTHER_R
                    listener.onBudsSettings()
                    AppState.detail("Buds status: revision ${e.status.revision}, EQ ${BudsProtocol.EQ_PRESETS.getOrElse(e.equalizer) { "?" }}, " +
                        "ANC ${if (e.anc) "on" else "off"}, case ${e.status.batteryCase?.let { "$it%" } ?: "not available"}")
                    updateBatteryText()
                }
                handshake()
            }
            BudsProtocol.NOISE_REDUCTION_MODE_UPDATE -> if (m.payload.isNotEmpty()) {
                Buds.anc = m.payload[0].toInt() == 1; AppState.changed()
            }
            BudsProtocol.MUTE_EARBUD_STATUS_UPDATED -> if (m.payload.size >= 2) {
                Buds.muteL = m.payload[0].toInt() == 1; Buds.muteR = m.payload[1].toInt() == 1; AppState.changed()
            }
            BudsProtocol.FIND_MY_EARBUDS_STOP -> { Buds.finding = false; AppState.changed() }
            BudsProtocol.DEBUG_GET_ALL_DATA -> BudsProtocol.parseBatteryDetails(m.payload)?.let {
                Buds.details = it; AppState.changed()
            }
            BudsProtocol.VERSION_INFO -> BudsProtocol.parseVersions(m.payload)?.let {
                Buds.versions = it; AppState.changed()
            }
            BudsProtocol.SELF_TEST -> BudsProtocol.parseSelfTest(m.payload)?.let {
                Buds.selfTest = it; Buds.selfTestAt = System.currentTimeMillis()
                val failed = it.filter { r -> !r.second }.map { r -> r.first }
                AppState.log(if (failed.isEmpty()) "Self test: all checks passed" else "Self test: failed – ${failed.joinToString()}")
            }
        }
    }

    private fun updateBatteryText() {
        AppState.battery = "L ${Buds.batteryL}%  ·  R ${Buds.batteryR}%" +
            (Buds.caseBattery?.let { "  ·  Case $it%" } ?: "")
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
        Buds.reset()
        // Keep a more specific message (e.g. "Can't open the Buds' settings channel") if we never connected.
        if (running && wasConnected) status("Disconnected")
    }

    private fun status(s: String) {
        if (AppState.connection != s) { AppState.connection = s; AppState.changed() }
    }

    private fun sleep(ms: Long) = Thread.sleep(ms)

    private fun msgName(id: Int) = when (id) {
        BudsProtocol.STATUS_UPDATED -> "STATUS"
        BudsProtocol.EXTENDED_STATUS_UPDATED -> "EXTENDED_STATUS"
        BudsProtocol.SPATIAL_AUDIO_DATA -> "HEAD_TRACKING"
        BudsProtocol.SET_TOUCHPAD_OTHER_OPTION -> "TOUCH_HOLD"
        BudsProtocol.TOUCH_UPDATED -> "TOUCH_LOCK"
        BudsProtocol.SPATIAL_AUDIO_CONTROL -> "HEAD_TRACKING_CONTROL"
        BudsProtocol.VERSION_INFO -> "VERSION_INFO"
        BudsProtocol.DEBUG_GET_ALL_DATA -> "BATTERY_DETAILS"
        BudsProtocol.MANAGER_INFO -> "MANAGER_INFO"
        BudsProtocol.NOISE_REDUCTION_MODE_UPDATE -> "ANC_UPDATE"
        BudsProtocol.SELF_TEST -> "SELF_TEST"
        else -> "msg $id"
    }

    /** Lists enabled Samsung apps that can also talk to the buds (e.g. Galaxy Wearable plugins). */
    private fun reportOtherBudsApps() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAppsReport < 60_000) return
        lastAppsReport = now
        try {
            val pm = ctx.packageManager
            val apps = pm.getInstalledApplications(0)
                .filter { it.enabled && (it.packageName.startsWith("com.samsung.accessory") ||
                    it.packageName == "com.samsung.android.app.watchmanager") }
                .map { it.packageName }
            if (apps.isEmpty()) AppState.detail("No Galaxy Wearable / Buds plugin apps are enabled")
            else {
                AppState.log("These Samsung apps are enabled and may be holding the buds: ${apps.joinToString()}")
                AppState.detail("Disable the Buds plugin (Settings → Apps) so only this app uses the buds' settings channel")
            }
        } catch (e: Exception) {
            AppState.detail("Couldn't check for Galaxy Wearable plugins: ${e.message}")
        }
    }
}
