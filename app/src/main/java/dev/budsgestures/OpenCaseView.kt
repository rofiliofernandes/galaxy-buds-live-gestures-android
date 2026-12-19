package dev.budsgestures

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * The open Galaxy Buds Live case, drawn in the buds' own colour, like Samsung's connect pop-up.
 * Drawn on a 350 × 430 design grid and scaled to the view, so it stays sharp at any size.
 */
class OpenCaseView(ctx: Context, colorId: Int) : View(ctx) {

    private val top: Int
    private val bottom: Int
    init {
        val (t, b) = when (BudImages.colorName(colorId)) {
            "white", "thombrown" -> "#F2F2F4" to "#C9C9CE"
            "bronze" -> "#E6C2A4" to "#A97E60"
            "red" -> "#C9443D" to "#741C18"
            "blue" -> "#46668F" to "#1C2C44"
            "grey" -> "#A2A2A8" to "#5A5A60"
            else -> "#3E3E44" to "#111113"
        }
        top = Color.parseColor(t); bottom = Color.parseColor(b)
    }

    private fun mix(a: Int, b: Int, f: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt())

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val s = minOf(width / W, height / H)
        c.save()
        c.translate((width - W * s) / 2f, (height - H * s) / 2f)
        c.scale(s, s)

        // Lid, tipped open behind the case
        val lid = Path().apply {
            moveTo(0f, 105f)
            cubicTo(-5f, 30f, 55f, 0f, 175f, 0f)
            cubicTo(295f, 0f, 355f, 30f, 350f, 105f)
            cubicTo(295f, 125f, 55f, 125f, 0f, 105f)
            close()
        }
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 0f, 0f, 125f, intArrayOf(mix(top, Color.WHITE, 0.12f), bottom, mix(bottom, Color.BLACK, 0.4f)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(lid, p)
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = mix(top, Color.WHITE, 0.3f); p.alpha = 150
        c.drawPath(Path().apply { moveTo(25f, 95f); cubicTo(85f, 107f, 265f, 107f, 325f, 95f) }, p)
        p.alpha = 255; p.style = Paint.Style.FILL
        p.color = mix(bottom, Color.BLACK, 0.5f)
        c.drawRoundRect(RectF(135f, 121f, 215f, 135f), 4f, 4f, p)

        // Case body and the inside tray
        p.shader = LinearGradient(0f, 130f, 0f, 430f, top, bottom, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(10f, 130f, 340f, 430f), 95f, 95f, p)
        p.shader = null
        p.color = mix(bottom, mix(top, bottom, 0.5f), 0.4f)
        c.drawRoundRect(RectF(27f, 145f, 323f, 413f), 82f, 82f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = mix(top, bottom, 0.6f)
        c.drawRoundRect(RectF(27f, 145f, 323f, 413f), 82f, 82f, p)
        p.style = Paint.Style.FILL

        // The two hollows the earbuds sit in (softer shadow on light cases)
        val light = Color.luminance(bottom) > 0.4f
        val deep = if (light) 0.3f else 0.75f
        val rim = if (light) 0.1f else 0.25f
        for ((cx, angle) in listOf(113f to -8f, 237f to 8f)) {
            c.save(); c.rotate(angle, cx, 275f)
            p.shader = RadialGradient(cx, 255f, 110f, mix(bottom, Color.BLACK, deep), mix(bottom, Color.BLACK, rim), Shader.TileMode.CLAMP)
            c.drawOval(RectF(cx - 62f, 177f, cx + 62f, 373f), p)
            p.shader = null
            c.restore()
        }

        // Little L and R marks under the hollows
        val mark = mix(top, bottom, 0.5f).let { if (Color.luminance(it) > 0.5f) mix(it, Color.BLACK, 0.35f) else mix(it, Color.WHITE, 0.3f) }
        p.textAlign = Paint.Align.CENTER; p.textSize = 14f; p.typeface = Typeface.DEFAULT
        for ((x, l) in listOf(143f to "L", 207f to "R")) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = mark
            c.drawCircle(x, 385f, 11f, p)
            p.style = Paint.Style.FILL
            c.drawText(l, x, 390f, p)
        }
        c.restore()
    }

    companion object {
        const val W = 350f
        const val H = 430f

        /**
         * The case with the real earbud pictures sitting in it, [widthDp] wide.
         * Returns the frame and the two earbud views (so they can be animated dropping in).
         */
        fun withBuds(ctx: Context, widthDp: Int): Triple<FrameLayout, ImageView, ImageView> {
            val d = ctx.resources.displayMetrics.density
            val w = widthDp * d
            val s = w / W
            val frame = FrameLayout(ctx)
            frame.addView(OpenCaseView(ctx, BudImages.deviceColor(Buds.colorL, Buds.colorR)),
                FrameLayout.LayoutParams(w.toInt(), (H * s).toInt()))
            fun bud(right: Boolean, x: Float) = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                BudImages.show(this, right, true)
                frame.addView(this, FrameLayout.LayoutParams((125 * s).toInt(), (154 * s).toInt()).apply {
                    leftMargin = (x * s).toInt(); topMargin = (180 * s).toInt()
                })
            }
            return Triple(frame, bud(false, 47f), bud(true, 178f))
        }
    }
}
