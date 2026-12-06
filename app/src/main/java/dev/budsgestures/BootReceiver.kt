package dev.budsgestures

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> if (Settings(ctx).startOnBoot && !Settings(ctx).userStopped) {
                try { GestureService.start(ctx) } catch (_: Exception) {}
            }
            // Installing an update stops the app; carry on straight away if the buds are connected
            Intent.ACTION_MY_PACKAGE_REPLACED -> BudsConnectReceiver.startIfBudsConnected(ctx, "app updated")
        }
    }
}
