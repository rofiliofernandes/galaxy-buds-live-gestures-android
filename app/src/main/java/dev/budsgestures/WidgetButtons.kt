package dev.budsgestures

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The widget's buttons. Not exported, so only the widget itself can press them: while these were
 * part of [BatteryWidget] (which has to be exported) any app on the phone could, including the
 * loud Find beep.
 */
class WidgetButtons : BroadcastReceiver() {
    companion object {
        const val ANC = "dev.budsgestures.WIDGET_TOGGLE_ANC"
        const val FIND = "dev.budsgestures.WIDGET_FIND"
        const val LOCK = "dev.budsgestures.WIDGET_LOCK"
        const val PLAY = "dev.budsgestures.WIDGET_PLAY"
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        val link = GestureService.instance?.link?.takeIf { Buds.connected }
        when (intent.action) {
            ANC -> link?.setAnc(!Buds.anc)
            // Plays a loud beep from both buds (or stops it) – for finding them nearby
            FIND -> if (Buds.finding) link?.findStop() else link?.findStart()
            LOCK -> if (link != null) GestureService.instance?.toggleTouchpadLock()
            PLAY -> CallNotificationListener.instance?.let { if (it.isPlaying()) it.pause() else it.play() }
            else -> return
        }
        BatteryWidget.update(ctx, force = true)
    }
}
