package dev.budsgestures

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A pretend phone call to practise the call gestures: it rings like a real call, and you can
 * nod / shake (or tap the buttons) to answer or decline, then tilt your head left and hold to
 * hang up. Nothing real is answered or hung up.
 */
class PracticeCallActivity : Activity() {

    companion object {
        const val EXTRA_START_IN_CALL = "in_call"
        fun start(ctx: Context, inCall: Boolean) =
            ctx.startActivity(Intent(ctx, PracticeCallActivity::class.java).putExtra(EXTRA_START_IN_CALL, inCall))
    }

    private enum class Phase { RINGING, IN_CALL, DONE }

    private lateinit var ui: Ui
    private val main = Handler(Looper.getMainLooper())
    private var phase = Phase.RINGING
    private var ringtone: Ringtone? = null
    private var callStart = 0L
    private var pulse: ValueAnimator? = null

    private lateinit var status: TextView
    private lateinit var hint: TextView
    private lateinit var avatar: TextView
    private lateinit var bottom: FrameLayout
    private val dots = mutableListOf<View>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        window.statusBarColor = Color.parseColor("#0B1B33")
        window.navigationBarColor = Color.BLACK

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#0B1B33"), Color.parseColor("#101826"), Color.BLACK))
            setPadding(ui.dp(24), ui.dp(48), ui.dp(24), ui.dp(48))
        }
        root.addView(ui.text("PRACTICE · not a real call", 12f, Color.parseColor("#8FB4FF"), bold = true).apply {
            letterSpacing = 0.12f; gravity = Gravity.CENTER
        })
        avatar = ui.text("P", 44f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#3E6FD8")) }
        }
        root.addView(avatar, LinearLayout.LayoutParams(ui.dp(112), ui.dp(112)).apply { topMargin = ui.dp(56) })
        root.addView(ui.text("Practice call", 30f, Color.WHITE).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(20), 0, 0) })
        status = ui.text("", 16f, Ui.C.SUB).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(6), 0, 0) }
        root.addView(status)

        val dotRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        repeat(3) {
            val d = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#33FFFFFF")) } }
            dots += d
            dotRow.addView(d, LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)).apply { leftMargin = ui.dp(8); rightMargin = ui.dp(8) })
        }
        root.addView(dotRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(36) })
        hint = ui.text("", 16f, Ui.C.TEXT).apply { gravity = Gravity.CENTER; setPadding(ui.dp(8), ui.dp(16), ui.dp(8), 0) }
        root.addView(hint)

        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        bottom = FrameLayout(this)
        root.addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)

        GestureService.instance?.practiceListener = { e, n -> main.post { onEvent(e, n) } }
        if (intent.getBooleanExtra(EXTRA_START_IN_CALL, false)) inCall() else ringing()
    }

    override fun onDestroy() {
        stopRinging()
        main.removeCallbacksAndMessages(null)
        GestureService.instance?.let { it.practiceListener = null; if (AppState.practising) it.endPractice() }
        super.onDestroy()
    }

    private val gesturesWork get() = GestureService.instance != null && Buds.connected

    // ------------------------------------------------------------------ phases

    private fun ringing() {
        phase = Phase.RINGING
        status.text = "Incoming call…"
        setDots(-1)
        hint.text = if (gesturesWork) "Nod once to answer\nShake your head once to decline"
                    else "Buds not connected – head gestures won't work.\nYou can still use the buttons."
        GestureService.instance?.startPractice(CallState.RINGING)
        startRinging()
        bottom.removeAllViews()
        bottom.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(callButton("Decline", Ui.C.RED, rotate = 135f) { finishCall("Declined", "You declined the call with the button.") })
            addView(View(this@PracticeCallActivity), LinearLayout.LayoutParams(ui.dp(96), 1))
            addView(callButton("Answer", Ui.C.GREEN, rotate = 0f, bounce = true) { answered(byGesture = false) })
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun answered(byGesture: Boolean) {
        stopRinging()
        if (byGesture) AppState.log("Practice: answered by nodding")
        inCall()
    }

    private fun inCall() {
        phase = Phase.IN_CALL
        stopRinging()
        callStart = SystemClock.elapsedRealtime()
        tickTimer()
        setDots(0)
        hint.text = if (gesturesWork) "Tilt your head to the left and hold.\nA beep every second – the call ends after 3 s."
                    else "Buds not connected – tap End to finish."
        GestureService.instance?.startPractice(CallState.IN_CALL)
        bottom.removeAllViews()
        bottom.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(callButton("End", Ui.C.RED, rotate = 135f) { finishCall("Call ended", "You ended the call with the button.") })
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun tickTimer() {
        if (phase != Phase.IN_CALL) return
        val s = (SystemClock.elapsedRealtime() - callStart) / 1000
        status.text = "%02d:%02d".format(s / 60, s % 60)
        main.postDelayed({ tickTimer() }, 500)
    }

    private fun finishCall(title: String, message: String) {
        if (phase == Phase.DONE) return
        phase = Phase.DONE
        stopRinging()
        GestureService.instance?.let { if (AppState.practising) it.endPractice() }
        status.text = title
        hint.text = message
        setDots(-1)
        avatar.animate().scaleX(0.9f).scaleY(0.9f).alpha(0.6f).setDuration(300).start()
        bottom.removeAllViews()
        bottom.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.bigButton(label = { "Practise again" }) {
                avatar.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(200).start()
                ringing()
            }.also { ui.refresh() })
            addView(ui.bigButton(label = { "Done" }, primary = { false }) { finish() }.apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(12)
            }.also { ui.refresh() })
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    // ------------------------------------------------------------------ gesture events

    private fun onEvent(e: GestureService.PracticeEvent, n: Int) {
        when (e) {
            GestureService.PracticeEvent.ANSWERED -> if (phase == Phase.RINGING) answered(byGesture = true)
            GestureService.PracticeEvent.DECLINED -> if (phase == Phase.RINGING)
                finishCall("Declined ✓", "You shook your head – a real call would have been declined.")
            GestureService.PracticeEvent.TICK -> if (phase == Phase.IN_CALL) {
                setDots(n); hint.text = "Keep holding… $n"
            }
            GestureService.PracticeEvent.CANCELLED -> if (phase == Phase.IN_CALL) {
                setDots(0); hint.text = "Straightened up – the call carries on.\nTilt left and hold to try again."
            }
            GestureService.PracticeEvent.HUNG_UP -> if (phase == Phase.IN_CALL) {
                setDots(3); finishCall("Call ended ✓", "You held the tilt for 3 s – a real call would have been hung up.")
            }
        }
    }

    private fun setDots(filled: Int) {
        dots.forEachIndexed { i, d ->
            d.visibility = if (filled < 0) View.INVISIBLE else View.VISIBLE
            (d.background as GradientDrawable).setColor(if (i < filled) Ui.C.RED else Color.parseColor("#33FFFFFF"))
        }
    }

    // ------------------------------------------------------------------ ring, buttons

    private fun startRinging() {
        stopRinging()
        try {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                isLooping = true
                play()
            }
        } catch (e: Exception) { AppState.detail("Practice ringtone failed: ${e.message}") }
        try {
            @Suppress("DEPRECATION")
            (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
                .vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 1200), 0))
        } catch (_: Exception) {}
        pulse = ObjectAnimator.ofFloat(1f, 1.08f).apply {
            duration = 700; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE
            addUpdateListener { val v = it.animatedValue as Float; avatar.scaleX = v; avatar.scaleY = v }
            start()
        }
    }

    private fun stopRinging() {
        try { ringtone?.stop() } catch (_: Exception) {}
        ringtone = null
        try {
            @Suppress("DEPRECATION")
            (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).cancel()
        } catch (_: Exception) {}
        pulse?.cancel(); pulse = null
        avatar.scaleX = 1f; avatar.scaleY = 1f
    }

    private fun callButton(label: String, color: Int, rotate: Float, bounce: Boolean = false, onClick: () -> Unit): View {
        val icon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_menu_call)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            rotation = rotate
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(18))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
            setOnClickListener { onClick() }
        }
        if (bounce) ObjectAnimator.ofFloat(icon, "translationY", 0f, -ui.dp(10).toFloat()).apply {
            duration = 500; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE; start()
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(icon, LinearLayout.LayoutParams(ui.dp(72), ui.dp(72)))
            addView(ui.text(label, 14f, Ui.C.TEXT).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(10), 0, 0) })
        }
    }
}
