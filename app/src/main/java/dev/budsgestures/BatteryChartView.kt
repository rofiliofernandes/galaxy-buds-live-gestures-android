package dev.budsgestures

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Line chart of left / right earbud battery over a time range. */
class BatteryChartView(ctx: Context) : View(ctx) {

    var entries: List<BatteryHistory.Entry> = emptyList()
        set(v) { field = v; invalidate() }
    var fromMs = 0L
    var toMs = 0L

    companion object {
        val LEFT = Color.parseColor("#3E91FF")
        val RIGHT = Color.parseColor("#FF9F0A")
    }

    private val d = ctx.resources.displayMetrics.density
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A2A2E"); strokeWidth = d; pathEffect = DashPathEffect(floatArrayOf(4 * d, 4 * d), 0f)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.C.SUB; textSize = 11 * d }
    private fun line(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c; strokeWidth = 2.5f * d; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND
    }
    private val lineL = line(LEFT)
    private val lineR = line(RIGHT)
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.C.SUB; textSize = 14 * d; textAlign = Paint.Align.CENTER }

    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(MeasureSpec.getSize(w), (200 * d).toInt())

    override fun onDraw(c: Canvas) {
        val left = 34 * d; val right = width - 8 * d; val top = 8 * d; val bottom = height - 22 * d
        for (p in listOf(0, 50, 100)) {
            val y = bottom - (bottom - top) * p / 100f
            c.drawLine(left, y, right, y, grid)
            c.drawText("$p%", 0f, y + 4 * d, label)
        }
        val span = (toMs - fromMs).coerceAtLeast(1)
        val fmt = SimpleDateFormat(if (span > 2 * 86_400_000L) "EEE" else "HH:mm", Locale.getDefault())
        for (i in 0..3) {
            val t = fromMs + span * i / 3
            val x = left + (right - left) * i / 3f
            val s = fmt.format(Date(t))
            c.drawText(s, (x - label.measureText(s) / 2).coerceIn(left, right - label.measureText(s)), height - 4 * d, label)
        }
        if (entries.size < 2) {
            c.drawText("No battery data in this period yet", width / 2f, (top + bottom) / 2, empty)
            return
        }
        fun x(t: Long) = left + (right - left) * ((t - fromMs).toFloat() / span)
        fun y(p: Int) = bottom - (bottom - top) * p / 100f
        // Step lines; break the line across gaps where the app wasn't connected (> 30 min)
        fun draw(pick: (BatteryHistory.Entry) -> Int, paint: Paint) {
            val path = Path()
            var prev: BatteryHistory.Entry? = null
            for (e in entries) {
                val p = prev
                if (p == null || e.t - p.t > 30 * 60_000L) path.moveTo(x(e.t), y(pick(e)))
                else { path.lineTo(x(e.t), y(pick(p))); path.lineTo(x(e.t), y(pick(e))) }
                prev = e
            }
            c.drawPath(path, paint)
        }
        draw({ it.left }, lineL)
        draw({ it.right }, lineR)
    }
}
