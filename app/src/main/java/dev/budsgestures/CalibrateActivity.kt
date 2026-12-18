package dev.budsgestures

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * Measures how these buds sit in the user's ears: turn, nod and tilt are each done once while
 * we record the head-tracking data, then the axes are saved for this pair of buds.
 * Every step starts with a beep, so you don't have to watch the screen.
 */
class CalibrateActivity : Activity() {

    private class Step(val title: String, val text: String, val seconds: Double)

    private val steps = listOf(
        Step("Look straight ahead", "Keep still…", 2.0),
        Step("Turn left and back", "Turn your head to the LEFT, back to the middle – twice", 5.0),
        Step("Look straight ahead", "Keep still…", 1.5),
        Step("Nod", "Nod your head DOWN and back up – twice", 5.0),
        Step("Look straight ahead", "Keep still…", 1.5),
        Step("Tilt left and hold", "Tilt your head to your LEFT shoulder and hold it there", 4.0),
    )

    private lateinit var ui: Ui
    private val main = Handler(Looper.getMainLooper())
    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var progress: ProgressBar
    private lateinit var button: TextView
    private var tone: ToneGenerator? = null

    @Volatile private var latest: DoubleArray? = null
    @Volatile private var recording: MutableList<DoubleArray>? = null
    private var base: DoubleArray? = null
    private var uprightPose: DoubleArray? = null
    private val recorded = mutableMapOf<Int, List<DoubleArray>>()
    private var running = false
    private var done = false          // finished successfully
    private var sawDrift = false
    private lateinit var again: TextView
    private var currentStep = -1
    private val raw = StringBuilder()        // every sample, for troubleshooting
    private var rawStart = 0L
    private lateinit var share: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val root = ui.screen("Calibrate head gestures", back = true)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ui.dp(24), ui.dp(28), ui.dp(24), ui.dp(28))
            background = ui.rounded(Ui.C.CARD, 26)
        }
        title = ui.text("", 24f, Ui.C.TEXT, bold = true).apply { gravity = Gravity.CENTER }
        body = ui.text("", 16f, Ui.C.SUB).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(12), 0, ui.dp(20)) }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressDrawable.setTint(Ui.C.ACCENT)
        }
        box.addView(title); box.addView(body)
        box.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(8)))
        root.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = ui.dp(12); rightMargin = ui.dp(12); topMargin = ui.dp(12)
        })
        button = ui.bigButton(label = { when { running -> "Cancel"; done -> "Done"; else -> "Start" } }) {
            when { running -> cancel(); done -> finish(); else -> start() }
        }
        root.addView(button.apply {
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = ui.dp(20); leftMargin = ui.dp(12); rightMargin = ui.dp(12) }
        })
        share = ui.bigButton(label = { "Share the recording" }, primary = { false }) {
            val text = "Buds Gestures head recording – ${AppState.deviceName}\nSteps: 0 still, 1 turn left & back x2, 2 still, 3 nod x2, 4 still, 5 tilt left & hold\n" +
                synchronized(raw) { raw.toString() }
            startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, text)
            }, "Share head recording"))
        }.apply {
            visibility = View.GONE
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = ui.dp(12); leftMargin = ui.dp(12); rightMargin = ui.dp(12) }
        }
        again = ui.bigButton(label = { "Calibrate again" }, primary = { false }) { start() }.apply {
            visibility = View.GONE
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = ui.dp(12); leftMargin = ui.dp(12); rightMargin = ui.dp(12) }
        }
        root.addView(again)
        root.addView(share)
        root.addView(ui.note("Sit or stand upright with both buds in. Each step starts with a beep and lasts a few seconds. " +
            "Make the movements clear but natural – like answering yes or no to someone."))
        ui.refresh()
        intro()
    }

    override fun onDestroy() {
        GestureService.instance?.calibrationListener = null
        main.removeCallbacksAndMessages(null)
        tone?.release()
        super.onDestroy()
    }

    private fun intro() {
        title.text = "Teach the app your head"
        body.text = "Takes about 20 seconds:\nturn left · nod · tilt left"
        progress.progress = 0
        progress.visibility = View.INVISIBLE
    }

    private fun start() {
        val svc = GestureService.instance
        if (svc == null || !Buds.connected) { ui.toast("Connect your buds first"); return }
        recorded.clear()
        share.visibility = View.GONE
        again.visibility = View.GONE
        done = false; sawDrift = false
        running = true; ui.refresh()
        synchronized(raw) { raw.setLength(0); raw.append("ms,step,w,x,y,z\n") }
        rawStart = android.os.SystemClock.elapsedRealtime()
        svc.calibrationListener = { q ->
            latest = q
            synchronized(raw) {
                raw.append(android.os.SystemClock.elapsedRealtime() - rawStart).append(',').append(currentStep)
                for (v in q) raw.append(',').append("%.4f".format(java.util.Locale.US, v))
                raw.append('\n')
            }
            recording?.let { r -> base?.let { b -> synchronized(r) { r += svc.rotationBetween(b, q) } } }
        }
        progress.visibility = View.VISIBLE
        main.postDelayed({ runStep(0) }, 400)
    }

    private fun cancel() {
        running = false; ui.refresh()
        GestureService.instance?.calibrationListener = null
        main.removeCallbacksAndMessages(null)
        recording = null
        intro()
    }

    private fun runStep(i: Int) {
        if (!running) return
        if (i >= steps.size) { finishCalibration(); return }
        val st = steps[i]
        currentStep = i
        title.text = st.title; body.text = st.text
        beep(if (i % 2 == 0) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_ACK)
        // Record every step: the moving ones for the axes, the still ones to check you were still
        base = latest
        if (i == 1) uprightPose = latest   // end of the first "Look straight ahead": head upright
        recording = mutableListOf()
        val total = (st.seconds * 1000).toLong()
        val startMs = System.currentTimeMillis()
        val tick = object : Runnable {
            override fun run() {
                if (!running) return
                if (GestureService.instance?.sensorDrifting == true) sawDrift = true
                val p = ((System.currentTimeMillis() - startMs) * 1000 / total).toInt()
                progress.progress = p.coerceAtMost(1000)
                if (p < 1000) main.postDelayed(this, 50)
            }
        }
        main.post(tick)
        main.postDelayed({
            recording?.let { r -> recorded[i] = synchronized(r) { r.toList() } }
            recording = null
            runStep(i + 1)
        }, total)
    }

    private fun finishCalibration() {
        running = false; ui.refresh()
        GestureService.instance?.calibrationListener = null
        progress.visibility = View.INVISIBLE
        currentStep = -1
        share.visibility = View.VISIBLE
        fun biggest(k: Int) = recorded[k].orEmpty().maxOfOrNull { kotlin.math.sqrt(it[0] * it[0] + it[1] * it[1] + it[2] * it[2]) } ?: 0.0
        AppState.detail("Calibration movement: turn %.2f rad (%d samples), nod %.2f (%d), tilt %.2f (%d)".format(
            biggest(1), recorded[1]?.size ?: 0, biggest(3), recorded[3]?.size ?: 0, biggest(5), recorded[5]?.size ?: 0))
        if ((0..5).sumOf { recorded[it]?.size ?: 0 } == 0) {
            beep(ToneGenerator.TONE_PROP_NACK)
            title.text = "No data from the buds"
            body.text = "The buds didn't send any head movement, so nothing could be measured.\n\n" +
                "Put both buds in the case, close the lid for 10 seconds, put them back in, wait until the app says Connected, then try again."
            AppState.log("Head calibration failed – the buds sent no head-tracking data")
            return
        }
        val stillMoved = listOf(0, 2, 4).maxOf { biggest(it) }
        AppState.detail("Calibration: biggest movement while keeping still %.2f rad".format(stillMoved))
        // 0.15: good calibrations measure 0.03–0.10; one with 0.35 (S23, 18 Dec) saved scrambled axes
        if (sawDrift || stillMoved > MAX_STILL) {
            beep(ToneGenerator.TONE_PROP_NACK)
            title.text = "Couldn't calibrate"
            body.text = if (sawDrift || stillMoved > 1.0)
                "The buds' motion sensor is spinning on its own, so the measurements are wrong.\n\n" +
                    "Put both buds in the case, close the lid for 10 seconds, put them back in, keep still for a few seconds, then try again."
            else "You moved during a \"Look straight ahead\" step. Keep your head still while those are shown, then try again."
            AppState.log("Head calibration not saved – " + if (sawDrift || stillMoved > 1.0) "the buds' sensor was drifting" else "moved during a still step")
            return
        }
        val axes = GestureDetector.calibrate(recorded[1].orEmpty(), recorded[3].orEmpty(), recorded[5].orEmpty())
        axes?.let { (t, n, l) ->
            fun f(v: DoubleArray) = v.joinToString(", ") { "%.2f".format(it) }
            AppState.detail("Calibrated axes – turn (${f(t)}), nod (${f(n)}), tilt (${f(l)})")
        }
        // The turn direction is the same for every Buds Live (straight up through the bud, give or
        // take how it sits). A turn axis far from that means the movements were muddled.
        val turnOff = axes?.let { Math.toDegrees(Math.acos(kotlin.math.abs(
            it.first.indices.sumOf { i -> it.first[i] * GestureDetector.TURN_LEFT[i] }).coerceAtMost(1.0))) }
        if (turnOff != null && turnOff > MAX_TURN_OFF_DEG) {
            beep(ToneGenerator.TONE_PROP_NACK)
            title.text = "That didn't look right"
            body.text = "The turning movement came out ${turnOff.toInt()}° away from where it always is for these buds, " +
                "so something else moved too. Sit still, turn only your head (not your body), and tap Start to try again."
            AppState.log("Head calibration not saved – turn direction %.0f° off (usually under 20°)".format(turnOff))
            return
        }
        if (axes == null) {
            beep(ToneGenerator.TONE_PROP_NACK)
            title.text = "Couldn't measure that"
            body.text = "One of the movements was too small or too similar to another. Tap Start to try again – a bit bigger this time."
            AppState.log("Head calibration failed – movements too small")
            return
        }
        Settings(this).setHeadAxes(AppState.deviceName, axes)
        Settings(this).setUpright(AppState.deviceName, uprightPose?.let { GestureDetector.upOf(it) })
        GestureService.instance?.applySettings()
        beep(ToneGenerator.TONE_PROP_ACK)
        done = true; ui.refresh()
        again.visibility = View.VISIBLE
        title.text = "All set ✓"
        body.text = "Head gestures are now tuned to ${AppState.deviceName.ifEmpty { "these buds" }}.\nTry them in Practice call."
        AppState.log("Head gestures calibrated for ${AppState.deviceName}")
    }

    private fun beep(type: Int) {
        try {
            tone?.release()
            tone = ToneGenerator(AudioManager.STREAM_MUSIC, 90).also { it.startTone(type, 180) }
        } catch (_: Exception) {}
    }

    companion object {
        const val MAX_STILL = 0.15          // rad moved during a "keep still" step
        const val MAX_TURN_OFF_DEG = 25.0   // turn axis vs the built-in one (good ones: 4–10°, the bad 18 Dec one: 38°)
    }
}
