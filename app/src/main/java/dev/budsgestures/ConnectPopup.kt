package dev.budsgestures

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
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
import android.widget.LinearLayout
import android.widget.TextView

/**
 * iPhone-style pop-up when the buds connect: a card slides in from the bottom (or top) showing both
 * earbuds and the case with their battery, then hides after a few seconds.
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
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
            text = s; textSize = size; setTextColor(color); gravity = Gravity.CENTER
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val popIns = mutableListOf<View>()            // pictures that drop in one after another
        val counters = mutableListOf<Pair<TextView, Int>>()   // percentages that count up
        fun budColumn(bud: View, pct: Int) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(bud); popIns += bud
            val t = text("0%", 15f, Ui.C.TEXT, bold = true).apply { setPadding(0, dp(6), 0, 0) }
            addView(t); counters += t to pct
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            background = GradientDrawable().apply { setColor(Color.parseColor("#F21C1C20")); cornerRadius = dp(28).toFloat() }
            elevation = dp(8).toFloat()
            addView(text(AppState.deviceName.ifEmpty { "Galaxy Buds" }, 17f, Ui.C.TEXT, bold = true))
            addView(text("Connected", 13f, Ui.C.SUB).apply { setPadding(0, dp(2), 0, dp(12)) })
            // Two equal halves – earbuds on the left, case on the right – so the content is
            // always centred in the card whatever the picture and text sizes are.
            fun half() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            val buds = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                addView(budColumn(BudImages.view(ctx, right = false, heightDp = 72), Buds.batteryL))
                addView(View(ctx), LinearLayout.LayoutParams(dp(8), 1))
                addView(budColumn(BudImages.view(ctx, right = true, heightDp = 72), Buds.batteryR))
            }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
                val c = Buds.caseBattery
                if (c == null) addView(buds, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                else {
                    addView(buds, half())
                    addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                        addView(View(ctx).apply {
                            background = GradientDrawable().apply { setColor(Color.parseColor("#3A3A42")); cornerRadius = dp(14).toFloat() }
                            popIns += this
                        }, LinearLayout.LayoutParams(dp(56), dp(44)))
                        addView(text("Case", 12f, Ui.C.SUB).apply { setPadding(0, dp(8), 0, 0) })
                        addView(text("0%", 15f, Ui.C.TEXT, bold = true).also { counters += it to c })
                    }, half())
                }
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
            counters.forEachIndexed { i, (tv, target) ->
                ValueAnimator.ofInt(0, target).apply {
                    startDelay = 350L + i * 120L; duration = 700; interpolator = DecelerateInterpolator()
                    addUpdateListener { tv.text = "${it.animatedValue}%" }
                    start()
                }
            }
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
        } catch (e: Exception) {
            AppState.detail("Couldn't show pop-up: ${e.message}")
            showNotification(ctx)
        }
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
