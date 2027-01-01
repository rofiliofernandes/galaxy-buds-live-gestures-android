package dev.budsgestures

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Pop-up when the buds connect, like Samsung's: a card slides in from the bottom (or top) showing the open
 * case with both earbuds in it and the battery of each, then hides after a few seconds.
 * Needs "Display over other apps"; without it a short heads-up notification is shown instead.
 */
object ConnectPopup {
    private const val CHANNEL = "buds_popup"
    private const val NOTIF_ID = 2
    private const val SHOW_MS = 6000L

    private val main = Handler(Looper.getMainLooper())
    private var current: View? = null

    fun canOverlay(ctx: Context) = SysSettings.canDrawOverlays(ctx)

    fun show(ctx: Context) {
        val app = ctx.applicationContext
        main.post { if (canOverlay(app)) showOverlay(app) else showNotification(app) }
    }

    private fun summary(): String =
        "L ${Buds.batteryL}%  ·  R ${Buds.batteryR}%" + (Buds.caseBattery?.let { "  ·  Case $it%" } ?: "")

    // ------------------------------------------------------------------ overlay card

    private fun showOverlay(ctx: Context) {
        dismiss(ctx)
        val top = Settings(ctx).popupTop
        popupAtTop = top
        val background = Settings(ctx).popupBackground
        val bare = background == 2     // no card: a dark edge keeps white text readable on anything
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun text(s: String, size: Float, color: Int, bold: Boolean = false) = (if (bare) OutlinedText(ctx) else TextView(ctx)).apply {
            text = s; textSize = size; setTextColor(color); gravity = Gravity.CENTER
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val popIns = mutableListOf<View>()            // earbuds that drop into the case one after another
        val readings = mutableListOf<Reading>()        // L, R and case: count up, and follow the buds while the card shows
        // One battery reading: the bud or case outline (as on the widget) and the percentage
        fun stat(icon: Int, letter: String?, read: () -> Int?, iconWidthDp: Int) = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(FrameLayout(ctx).apply {
                clipChildren = false
                if (bare) for ((x, y) in listOf(-1 to -1, 1 to -1, -1 to 1, 1 to 1)) addView(ImageView(ctx).apply {
                    setImageResource(icon); setColorFilter(Color.parseColor("#E0000000")); translationX = x * d; translationY = y * d
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                addView(ImageView(ctx).apply { setImageResource(icon); setColorFilter(Ui.C.TEXT) },
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                if (letter != null) addView(text(letter, 9f, Ui.C.TEXT, bold = true).apply {
                    setPadding(if (letter == "R") dp(2) else 0, dp(6), if (letter == "L") dp(2) else 0, 0)
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }, LinearLayout.LayoutParams(dp(iconWidthDp), dp(28)))
            val t = text("–", 17f, Ui.C.TEXT, bold = true).apply { setPadding(dp(6), 0, if (bare) dp(2) else 0, 0) }
            addView(t)
            readings += Reading(t, read, isCase = letter == null)
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            if (!bare) {
                this.background = GradientDrawable().apply {
                    setColor(if (background == 1) Color.BLACK else Color.parseColor("#F21C1C20")); cornerRadius = dp(28).toFloat()
                }
                elevation = dp(8).toFloat()
            }
            addView(text(AppState.deviceName.ifEmpty { "Galaxy Buds" }, 17f, Ui.C.TEXT, bold = true))
            addView(text("Connected", 13f, if (bare) Ui.C.TEXT else Ui.C.SUB).apply { setPadding(0, dp(2), 0, dp(10)) })
            // The open case in the buds' colour, with the real earbud pictures sitting in it – like Samsung's card
            val (case, left, right) = OpenCaseView.withBuds(ctx, 150)
            popIns += left; popIns += right
            addView(case, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, 0)
                addView(stat(R.drawable.ic_bud_left, "L", { Buds.batteryL }, 18))
                addView(View(ctx), LinearLayout.LayoutParams(dp(24), 1))
                addView(stat(R.drawable.ic_bud_right, "R", { Buds.batteryR }, 18))
                // The case always gets its slot: right after connecting its level often hasn't
                // arrived yet (21 Dec: the card showed only L and R), so it fills in when it does
                addView(View(ctx), LinearLayout.LayoutParams(dp(24), 1))
                addView(stat(R.drawable.ic_case, null, { Buds.caseBattery }, 28))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            setOnClickListener {
                dismiss(ctx)
                ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }

        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = if (top) Gravity.TOP else Gravity.BOTTOM
            y = if (top) dp(36) else dp(24)
            horizontalMargin = 0f
        }
        val holder = LinearLayout(ctx).apply {
            setPadding(dp(12), 0, dp(12), 0)
            addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        try {
            wm.addView(holder, lp)
            current = holder
            // Slide up with a little overshoot, then drop the earbuds and case in one by one
            // and count the batteries up – like the iPhone AirPods card.
            holder.translationY = (if (top) -dp(320) else dp(320)).toFloat()
            holder.animate().translationY(0f).setDuration(450).setInterpolator(OvershootInterpolator(0.9f)).start()
            popIns.forEachIndexed { i, v ->
                v.alpha = 0f; v.scaleX = 0.6f; v.scaleY = 0.6f; v.translationY = -dp(24).toFloat()
                v.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                    .setStartDelay(250L + i * 120L).setDuration(420).setInterpolator(OvershootInterpolator(1.6f)).start()
            }
            readings.forEachIndexed { i, r -> r.update(350L + i * 120L) }
            // Swipe down to dismiss; a tap opens the app
            var downY = 0f
            card.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downY = e.rawY; main.removeCallbacks(autoHide); true }
                    // Swipe towards the nearest screen edge to dismiss
                    MotionEvent.ACTION_MOVE -> {
                        val dy = e.rawY - downY
                        holder.translationY = if (top) dy.coerceAtMost(0f) else dy.coerceAtLeast(0f); true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val dy = (e.rawY - downY) * (if (top) -1 else 1)
                        when {
                            dy > dp(60) -> dismiss(ctx)
                            kotlin.math.abs(dy) < dp(8) && e.actionMasked == MotionEvent.ACTION_UP -> v.performClick()
                            else -> { holder.animate().translationY(0f).setDuration(200).start(); main.postDelayed(autoHide, SHOW_MS) }
                        }
                        true
                    }
                    else -> false
                }
            }
            autoHideCtx = ctx
            main.postDelayed(autoHide, SHOW_MS)
            follow(readings, holder)
        } catch (e: Exception) {
            AppState.detail("Couldn't show pop-up: ${e.message}")
            showNotification(ctx)
        }
    }

    /** White text with a black outline, for the pop-up without a card: readable on a white page too. */
    private class OutlinedText(ctx: Context) : TextView(ctx) {
        override fun onDraw(canvas: Canvas) {
            // The outline goes on with the paint directly: setTextColor here would ask for another draw, forever
            layout?.let {
                paint.style = Paint.Style.STROKE
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeWidth = 2.5f * resources.displayMetrics.density
                paint.color = Color.BLACK
                canvas.save()
                canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
                it.draw(canvas)
                canvas.restore()
                paint.style = Paint.Style.FILL
            }
            super.onDraw(canvas)   // sets its own colour again
        }
    }

    /**
     * One percentage on the card. Right after the case opens a bud often reports 0 until it has
     * linked up with the other one (21 Dec: the card said L 0% while the widget said 100%), and the
     * case reports a moment later – so a missing or 0 reading shows "–" and counts up when it arrives.
     */
    private class Reading(val tv: TextView, val read: () -> Int?, val isCase: Boolean) {
        var shown: Int? = null
        private var anim: ValueAnimator? = null
        fun update(delay: Long = 0) {
            val v = read()?.takeIf { if (isCase) it >= 0 else it > 0 } ?: return
            if (v == shown) return
            val from = shown ?: 0
            shown = v
            anim?.cancel()
            anim = ValueAnimator.ofInt(from, v).apply {
                startDelay = delay; duration = 700; interpolator = DecelerateInterpolator()
                addUpdateListener { tv.text = "${it.animatedValue}%" }
                start()
            }
        }
    }

    /** Keeps the numbers in step with the buds for as long as this card is on screen. */
    private fun follow(readings: List<Reading>, card: View) {
        main.postDelayed({
            if (current !== card) return@postDelayed
            readings.forEach { it.update() }
            follow(readings, card)
        }, 300)
    }

    private var autoHideCtx: Context? = null
    private var popupAtTop = false
    private val autoHide = Runnable { autoHideCtx?.let { dismiss(it) } }

    private fun dismiss(ctx: Context) {
        main.removeCallbacks(autoHide)
        val v = current ?: return
        current = null
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val away = v.height.toFloat() + 200f
        v.animate().translationY(if (popupAtTop) -away else away).setDuration(250).withEndAction {
            try { wm.removeView(v) } catch (_: Exception) {}
        }.start()
    }

    // ------------------------------------------------------------------ fallback: heads-up notification

    private fun showNotification(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Buds connected pop-up", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, 3, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(NOTIF_ID, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("${AppState.deviceName.ifEmpty { "Galaxy Buds" }} connected")
            .setContentText(summary())
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(8000)
            .build())
    }
}
