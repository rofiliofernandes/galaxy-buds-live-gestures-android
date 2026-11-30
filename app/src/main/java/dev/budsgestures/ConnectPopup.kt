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
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView

/**
 * iPhone-style pop-up when the buds connect: a card slides up from the bottom showing both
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
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
            text = s; textSize = size; setTextColor(color); gravity = Gravity.CENTER
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        fun budColumn(bud: View, pct: Int) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(bud)
            addView(text("$pct%", 15f, Ui.C.TEXT, bold = true).apply { setPadding(0, dp(6), 0, 0) })
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            background = GradientDrawable().apply { setColor(Color.parseColor("#F21C1C20")); cornerRadius = dp(28).toFloat() }
            elevation = dp(8).toFloat()
            addView(text(AppState.deviceName.ifEmpty { "Galaxy Buds" }, 17f, Ui.C.TEXT, bold = true))
            addView(text("Connected", 13f, Ui.C.SUB).apply { setPadding(0, dp(2), 0, dp(12)) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
                addView(budColumn(BudImages.view(ctx, right = false, heightDp = 72), Buds.batteryL))
                addView(View(ctx), LinearLayout.LayoutParams(dp(8), 1))
                addView(budColumn(BudImages.view(ctx, right = true, heightDp = 72), Buds.batteryR))
                Buds.caseBattery?.let { c ->
                    addView(View(ctx), LinearLayout.LayoutParams(dp(28), 1))
                    addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                        addView(View(ctx).apply {
                            background = GradientDrawable().apply { setColor(Color.parseColor("#3A3A42")); cornerRadius = dp(14).toFloat() }
                        }, LinearLayout.LayoutParams(dp(56), dp(44)))
                        addView(text("Case", 12f, Ui.C.SUB).apply { setPadding(0, dp(8), 0, 0) })
                        addView(text("$c%", 15f, Ui.C.TEXT, bold = true))
                    })
                }
            })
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
            gravity = Gravity.BOTTOM
            y = dp(24)
            horizontalMargin = 0f
        }
        val holder = LinearLayout(ctx).apply {
            setPadding(dp(12), 0, dp(12), 0)
            addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        try {
            wm.addView(holder, lp)
            current = holder
            holder.translationY = dp(240).toFloat()
            holder.animate().translationY(0f).setDuration(350).setInterpolator(DecelerateInterpolator()).start()
            main.postDelayed({ dismiss(ctx) }, SHOW_MS)
        } catch (e: Exception) {
            AppState.detail("Couldn't show pop-up: ${e.message}")
            showNotification(ctx)
        }
    }

    private fun dismiss(ctx: Context) {
        val v = current ?: return
        current = null
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        v.animate().translationY(v.height.toFloat() + 100f).setDuration(250).withEndAction {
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
