package dev.budsgestures

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews

/** Home-screen widget: battery of each earbud and the case, connection, and buttons for noise cancelling and Find my buds. */
class BatteryWidget : AppWidgetProvider() {

    companion object {
        private const val ACTION_TOGGLE_ANC = "dev.budsgestures.WIDGET_TOGGLE_ANC"
        private const val ACTION_FIND = "dev.budsgestures.WIDGET_FIND"
        private var lastSignature = ""
        private const val BRIGHT = 0xFFFAFAFA.toInt()
        private const val DIM = 0xFF9A9AA0.toInt()

        /** Numbers, bud and case outlines and the L / R letters: bright when live, grey when last known. */
        private fun tint(v: RemoteViews, color: Int) {
            for (id in listOf(R.id.widget_left, R.id.widget_right, R.id.widget_case, R.id.widget_left_letter, R.id.widget_right_letter))
                v.setTextColor(id, color)
            for (id in listOf(R.id.widget_left_icon, R.id.widget_right_icon, R.id.widget_case_icon))
                v.setInt(id, "setColorFilter", color)
        }

        /** Redraws all widgets (cheap no-op if nothing visible changed). */
        fun update(ctx: Context, force: Boolean = false) {
            val connected = Buds.connected && GestureService.instance != null
            val case = Buds.caseBattery
            val sig = listOf(connected, Buds.batteryL, Buds.batteryR, case, Buds.anc, Buds.finding, Buds.caseAvailableNow, AppState.deviceName).joinToString()
            if (!force && sig == lastSignature) return
            lastSignature = sig

            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, BatteryWidget::class.java))
            if (ids.isEmpty()) return

            val v = RemoteViews(ctx.packageName, R.layout.widget_battery)
            v.setTextViewText(R.id.widget_title, if (connected) AppState.deviceName.ifEmpty { "Galaxy Buds" } else "Galaxy Buds")
            if (connected) {
                tint(v, BRIGHT)
                v.setTextViewText(R.id.widget_left, "${Buds.batteryL}%")
                v.setTextViewText(R.id.widget_right, "${Buds.batteryR}%")
                // "~" = last known (the case only reports with a bud inside)
                v.setTextViewText(R.id.widget_case, case?.let { if (Buds.caseAvailableNow) "$it%" else "~$it%" } ?: "–")
                v.setViewVisibility(R.id.widget_status, View.GONE)   // the ANC button already shows it
                v.setViewVisibility(R.id.widget_values, View.VISIBLE)
                v.setViewVisibility(R.id.widget_buttons, View.VISIBLE)
                v.setTextViewText(R.id.widget_anc, if (Buds.anc) "ANC on" else "ANC off")
                v.setInt(R.id.widget_anc, "setBackgroundResource",
                    if (Buds.anc) R.drawable.widget_pill_on else R.drawable.widget_pill_off)
                v.setTextViewText(R.id.widget_find, if (Buds.finding) "Stop" else "Find")
                v.setInt(R.id.widget_find, "setBackgroundResource",
                    if (Buds.finding) R.drawable.widget_pill_on else R.drawable.widget_pill_off)
            } else {
                // Not connected: the last levels the app saw, greyed, and when (18 Dec: a blank
                // widget said nothing about the buds sitting in the case)
                BatteryHistory.init(ctx.filesDir)
                val last = BatteryHistory.last(AppState.deviceName)
                fun pct(x: Int?) = if (x == null || x <= 0) "–" else "$x%"
                v.setTextViewText(R.id.widget_title, last?.pair?.ifEmpty { null } ?: AppState.deviceName.ifEmpty { "Galaxy Buds" })
                v.setTextViewText(R.id.widget_left, pct(last?.left))
                v.setTextViewText(R.id.widget_right, pct(last?.right))
                v.setTextViewText(R.id.widget_case, pct(last?.case ?: AppState.deviceName.let { Settings(ctx).lastCase(it)?.first }))
                tint(v, DIM)
                // time in the phone's own 12- or 24-hour style; the date if it was over a day ago
                val seen = last?.let { "Not connected · seen " + (
                    if (System.currentTimeMillis() - it.t < 86_400_000L) android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(it.t))
                    else java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date(it.t))) }
                v.setTextViewText(R.id.widget_status, seen ?: "Not connected")
                v.setViewVisibility(R.id.widget_status, View.VISIBLE)
                v.setViewVisibility(R.id.widget_values, View.VISIBLE)
                v.setViewVisibility(R.id.widget_buttons, View.GONE)
            }
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.widget_root, open)
            val anc = PendingIntent.getBroadcast(ctx, 1,
                Intent(ctx, BatteryWidget::class.java).setAction(ACTION_TOGGLE_ANC),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.widget_anc, anc)
            val find = PendingIntent.getBroadcast(ctx, 2,
                Intent(ctx, BatteryWidget::class.java).setAction(ACTION_FIND),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.widget_find, find)
            mgr.updateAppWidget(ids, v)
        }
    }

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = update(ctx, force = true)

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == ACTION_TOGGLE_ANC) {
            val link = GestureService.instance?.link
            if (link != null && Buds.connected) link.setAnc(!Buds.anc)
            update(ctx, force = true)
        }
        if (intent.action == ACTION_FIND) {
            // Plays a loud beep from both buds (or stops it) – for finding them nearby
            val link = GestureService.instance?.link
            if (link != null && Buds.connected) { if (Buds.finding) link.findStop() else link.findStart() }
            update(ctx, force = true)
        }
    }
}
