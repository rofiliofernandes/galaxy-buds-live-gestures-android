package dev.budsgestures

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews

/**
 * Home-screen widget: battery of each earbud and the case, with buttons for noise cancelling, music,
 * touch lock and Find my buds. It has a layout for every space ([WidgetSize]); inside each one
 * everything shares the room by weight and text shrinks to fit, so nothing is ever cut off.
 */
class BatteryWidget : AppWidgetProvider() {

    companion object {
        private const val ACTION_TOGGLE_ANC = "dev.budsgestures.WIDGET_TOGGLE_ANC"
        private const val ACTION_FIND = "dev.budsgestures.WIDGET_FIND"
        private const val ACTION_LOCK = "dev.budsgestures.WIDGET_LOCK"
        private const val ACTION_PLAY = "dev.budsgestures.WIDGET_PLAY"
        private var lastSignature = ""
        private const val BRIGHT = 0xFFFAFAFA.toInt()
        private const val DIM = 0xFF9A9AA0.toInt()
        private const val TRACK = 0xFF3A3A40.toInt()
        private const val RING_PX = 180

        private fun layout(s: WidgetSize) = when (s) {
            WidgetSize.SMALL -> R.layout.widget_small
            WidgetSize.TALL -> R.layout.widget_tall
            WidgetSize.STRIP -> R.layout.widget_strip
            WidgetSize.STRIP_BUTTONS -> R.layout.widget_strip_buttons
            WidgetSize.SQUARE -> R.layout.widget_square
            WidgetSize.WIDE -> R.layout.widget_wide
            WidgetSize.BIG -> R.layout.widget_big
        }

        private class Cell(val pct: Int?, val live: Boolean, val ring: Bitmap)
        private class State(val connected: Boolean, val title: String, val status: String,
                            val left: Cell, val right: Cell, val case: Cell, val playing: Boolean)

        private fun playing() = CallNotificationListener.instance?.isPlaying() == true

        /** Redraws all widgets (cheap no-op if nothing visible changed). */
        fun update(ctx: Context, force: Boolean = false) {
            val connected = Buds.connected && GestureService.instance != null
            val sig = listOf(connected, Buds.batteryL, Buds.batteryR, Buds.caseBattery, Buds.anc, Buds.finding,
                Buds.caseAvailableNow, AppState.deviceName, AppState.touchLocked, playing()).joinToString()
            if (!force && sig == lastSignature) return
            lastSignature = sig

            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, BatteryWidget::class.java))
            if (ids.isEmpty()) return
            val state = state(ctx, connected)
            if (Build.VERSION.SDK_INT >= 31) {
                // all layouts at once: the launcher switches between them while you resize
                mgr.updateAppWidget(ids, RemoteViews(WidgetSize.entries.associate {
                    SizeF(it.w.toFloat(), it.h.toFloat()) to views(ctx, it, state)
                }))
            } else for (id in ids) {
                val o = mgr.getAppWidgetOptions(id)
                val land = ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                val w = o.getInt(if (land) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                val h = o.getInt(if (land) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                mgr.updateAppWidget(id, views(ctx, if (w == 0 || h == 0) WidgetSize.SQUARE else WidgetSize.of(w, h), state))
            }
        }

        private fun state(ctx: Context, connected: Boolean): State {
            fun cell(pct: Int?, live: Boolean, icon: Int, letter: String?): Cell {
                val p = pct?.takeIf { it > 0 }
                return Cell(p, live && p != null, ring(ctx, p, live, icon, letter))
            }
            if (connected) return State(true, AppState.deviceName.ifEmpty { "Galaxy Buds" }, "",
                cell(Buds.batteryL, true, R.drawable.ic_bud_left, "L"), cell(Buds.batteryR, true, R.drawable.ic_bud_right, "R"),
                // grey = last known (the case only reports with a bud inside)
                cell(Buds.caseBattery, Buds.caseAvailableNow, R.drawable.ic_case, null), playing())
            // Not connected: the last levels the app saw, greyed, and when (18 Dec: a blank
            // widget said nothing about the buds sitting in the case)
            BatteryHistory.init(ctx.filesDir)
            val last = BatteryHistory.last(AppState.deviceName)
            val pair = last?.pair?.ifEmpty { null } ?: AppState.deviceName
            // time in the phone's own 12- or 24-hour style; the date if it was over a day ago
            val seen = last?.let { "Not connected · " + (
                if (System.currentTimeMillis() - it.t < 86_400_000L) android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(it.t))
                else java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date(it.t))) }
            return State(false, pair.ifEmpty { "Galaxy Buds" }, seen ?: "Not connected",
                cell(last?.left, false, R.drawable.ic_bud_left, "L"), cell(last?.right, false, R.drawable.ic_bud_right, "R"),
                cell(last?.case ?: Settings(ctx).lastCase(pair)?.first, false, R.drawable.ic_case, null), playing())
        }

        /** A battery ring with the bud or case in the middle. */
        private fun ring(ctx: Context, pct: Int?, live: Boolean, icon: Int, letter: String?): Bitmap {
            val s = RING_PX.toFloat()
            val bmp = Bitmap.createBitmap(RING_PX, RING_PX, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.style = Paint.Style.STROKE; p.strokeWidth = s * 0.09f; p.strokeCap = Paint.Cap.ROUND
            val o = RectF(s * 0.06f, s * 0.06f, s * 0.94f, s * 0.94f)
            p.color = TRACK
            c.drawArc(o, 135f, 270f, false, p)
            if (pct != null) {
                p.color = when { !live -> DIM; pct <= 15 -> Ui.C.RED; pct <= 30 -> Ui.C.AMBER; else -> Ui.C.GREEN }
                c.drawArc(o, 135f, 270f * pct.coerceIn(1, 100) / 100f, false, p)
            }
            val tint = if (live) BRIGHT else DIM
            val (w, h) = if (letter != null) s * 0.34f to s * 0.51f else s * 0.48f to s * 0.48f
            ctx.getDrawable(icon)?.mutate()?.let {
                it.setTint(tint)
                it.setBounds(((s - w) / 2).toInt(), ((s - h) / 2).toInt(), ((s + w) / 2).toInt(), ((s + h) / 2).toInt())
                it.draw(c)
            }
            if (letter != null) {
                val t = Paint(Paint.ANTI_ALIAS_FLAG)
                t.color = tint; t.textSize = s * 0.17f; t.typeface = Typeface.DEFAULT_BOLD; t.textAlign = Paint.Align.CENTER
                c.drawText(letter, s * (if (letter == "L") 0.485f else 0.515f), s * 0.60f, t)
            }
            return bmp
        }

        private fun views(ctx: Context, size: WidgetSize, s: State): RemoteViews {
            val v = RemoteViews(ctx.packageName, layout(size))
            val rings = size == WidgetSize.SQUARE || size == WidgetSize.WIDE || size == WidgetSize.BIG
            fun cell(c: Cell, text: Int, ring: Int, icon: Int, name: String) {
                val color = if (c.live) BRIGHT else DIM
                v.setTextViewText(text, c.pct?.let { "$it%" } ?: "–")
                // with no ring to show it, a low level colours the number
                v.setTextColor(text, if (rings || !c.live || c.pct == null || c.pct > 30) color else if (c.pct <= 15) Ui.C.RED else Ui.C.AMBER)
                v.setContentDescription(text, "$name " + (c.pct?.let { "$it percent" } ?: "unknown"))
                if (rings) v.setImageViewBitmap(ring, c.ring) else v.setInt(icon, "setColorFilter", color)
            }
            cell(s.left, R.id.widget_left, R.id.widget_left_ring, R.id.widget_left_icon, "Left earbud")
            cell(s.right, R.id.widget_right, R.id.widget_right_ring, R.id.widget_right_icon, "Right earbud")
            cell(s.case, R.id.widget_case, R.id.widget_case_ring, R.id.widget_case_icon, "Case")
            if (rings) {
                // the pair's code, "(0BAE)", only where there's room for it
                v.setTextViewText(R.id.widget_title, if (size == WidgetSize.SQUARE) s.title.substringBefore(" (") else s.title)
                v.setTextViewText(R.id.widget_status, s.status)
                v.setViewVisibility(R.id.widget_status, if (s.connected) View.GONE else View.VISIBLE)
            }
            v.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            if (size == WidgetSize.SMALL || size == WidgetSize.STRIP) return v     // no room for buttons

            v.setViewVisibility(R.id.widget_buttons, if (s.connected) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.widget_connect, if (s.connected) View.GONE else View.VISIBLE)
            v.setOnClickPendingIntent(R.id.widget_connect, PendingIntent.getActivity(ctx, 5,
                Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            val labels = size == WidgetSize.WIDE || size == WidgetSize.BIG
            fun button(id: Int, icon: Int, label: Int, on: Boolean, image: Int, text: String, spoken: String, action: String, code: Int) {
                v.setInt(id, "setBackgroundResource", if (on) R.drawable.widget_pill_on else R.drawable.widget_pill_off)
                v.setImageViewResource(icon, image)
                v.setContentDescription(id, spoken)
                if (labels) v.setTextViewText(label, text)
                v.setOnClickPendingIntent(id, PendingIntent.getBroadcast(ctx, code, Intent(ctx, BatteryWidget::class.java).setAction(action),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            button(R.id.widget_anc, R.id.widget_anc_icon, R.id.widget_anc_label, Buds.anc, R.drawable.ic_w_anc,
                "ANC", if (Buds.anc) "Noise cancelling on" else "Noise cancelling off", ACTION_TOGGLE_ANC, 1)
            button(R.id.widget_find, R.id.widget_find_icon, R.id.widget_find_label, Buds.finding, R.drawable.ic_w_find,
                if (Buds.finding) "Stop" else "Find", "Find my buds", ACTION_FIND, 2)
            button(R.id.widget_play, R.id.widget_play_icon, R.id.widget_play_label, false, if (s.playing) R.drawable.ic_w_pause else R.drawable.ic_w_play,
                if (s.playing) "Pause" else "Play", if (s.playing) "Pause" else "Play", ACTION_PLAY, 3)
            if (labels) button(R.id.widget_lock, R.id.widget_lock_icon, R.id.widget_lock_label, AppState.touchLocked == true, R.drawable.ic_w_lock,
                "Lock", if (AppState.touchLocked == true) "Touch locked" else "Touch not locked", ACTION_LOCK, 4)
            return v
        }
    }

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = update(ctx, force = true)

    /** Resized (Android 12+ switches layouts by itself). */
    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle?) = update(ctx, force = true)

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        val link = GestureService.instance?.link?.takeIf { Buds.connected }
        when (intent.action) {
            ACTION_TOGGLE_ANC -> link?.setAnc(!Buds.anc)
            // Plays a loud beep from both buds (or stops it) – for finding them nearby
            ACTION_FIND -> if (Buds.finding) link?.findStop() else link?.findStart()
            ACTION_LOCK -> if (link != null) GestureService.instance?.toggleTouchpadLock()
            ACTION_PLAY -> CallNotificationListener.instance?.let { if (it.isPlaying()) it.pause() else it.play() }
            else -> return
        }
        update(ctx, force = true)
    }
}
