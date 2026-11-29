package dev.budsgestures

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Starts the gesture service as soon as Galaxy Buds connect over Bluetooth, and lets it stop
 * after they disconnect – so you never have to open the app and press Start.
 * (Android allows starting a connected-device service from this Bluetooth broadcast.)
 */
class BudsConnectReceiver : BroadcastReceiver() {

    @SuppressLint("MissingPermission")
    override fun onReceive(ctx: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= 31 &&
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val device: BluetoothDevice = (if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else legacyDevice(intent)) ?: return
        val name = try { device.name } catch (_: SecurityException) { null } ?: return
        if (!name.contains("Buds", ignoreCase = true)) return

        AppState.init(ctx)
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                if (!Settings(ctx).autoConnect || GestureService.instance != null) return
                AppState.detail("$name connected over Bluetooth – starting automatically")
                try { GestureService.start(ctx) } catch (e: Exception) {
                    AppState.log("Couldn't start automatically: ${e.message}")
                }
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> GestureService.instance?.onBudsBluetoothDisconnected(name)
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyDevice(intent: Intent): BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
}
