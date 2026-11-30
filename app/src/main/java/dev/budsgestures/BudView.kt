package dev.budsgestures

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

/**
 * An original, stylised drawing of one bean-shaped earbud (not a product photo).
 * [mirrored] draws the right earbud. [active] = false fades it (e.g. not connected).
 */
class BudView(ctx: Context, private val mirrored: Boolean) : View(ctx) {

    var active = true
        set(v) { field = v; invalidate() }

    // Shape in a 76 x 156 design box
    private val shape = Path().apply {
        moveTo(38f, 4f)
        cubicTo(62f, 2f, 74f, 24f, 70f, 46f)
        cubicTo(67f, 62f, 58f, 70f, 60f, 86f)
        cubicTo(62f, 104f, 72f, 118f, 62f, 136f)
        cubicTo(52f, 152f, 26f, 154f, 14f, 136f)
        cubicTo(2f, 118f, 2f, 92f, 6f, 70f)
        cubicTo(10f, 46f, 2f, 10f, 38f, 4f)
        close()
    }
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, 76f, 156f,
            intArrayOf(Color.parseColor("#8A8A94"), Color.parseColor("#45454D"), Color.parseColor("#1E1E22")),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f; color = Color.parseColor("#5C5C66")
    }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; alpha = 70 }
    private val mic = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; alpha = 140 }

    override fun onMeasure(w: Int, h: Int) {
        val d = resources.displayMetrics.density
        setMeasuredDimension((44 * d).toInt(), (90 * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        val s = minOf(width / 76f, height / 156f)
        c.save()
        c.translate((width - 76 * s) / 2, (height - 156 * s) / 2)
        if (mirrored) { c.translate(76 * s, 0f); c.scale(-1f, 1f) }
        c.scale(s, s)
        val a = if (active) 255 else 80
        body.alpha = a; rim.alpha = a; shine.alpha = if (active) 70 else 25; mic.alpha = if (active) 140 else 50
        c.drawPath(shape, body)
        c.drawPath(shape, rim)
        c.save(); c.rotate(-12f, 30f, 40f); c.drawOval(RectF(21f, 20f, 39f, 60f), shine); c.restore()
        c.drawCircle(38f, 112f, 4f, mic)
        c.restore()
    }
}
