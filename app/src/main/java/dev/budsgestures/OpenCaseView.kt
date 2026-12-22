package dev.budsgestures

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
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

    private val wellL = ctx.getDrawable(R.drawable.case_well_left)!!.mutate()
    private val wellR = ctx.getDrawable(R.drawable.case_well_right)!!.mutate()

    /** Seen from straight above, like Samsung's picture: lid flipped up behind, buds lying in bean-shaped hollows. */
    override fun onDraw(c: Canvas) {
        val s = minOf(width / W, height / H)
        c.save()
        c.translate((width - W * s) / 2f, (height - H * s) / 2f)
        c.scale(s, s)
        val light = Color.luminance(bottom) > 0.4f

        // Lid, flipped open behind the case: glossy outside, its inside facing us
        val lid = Path().apply {
            moveTo(40f, 118f); lineTo(310f, 118f)
            quadTo(345f, 118f, 345f, 85f); lineTo(345f, 62f)
            cubicTo(345f, 22f, 305f, 2f, 262f, 2f); lineTo(88f, 2f)
            cubicTo(45f, 2f, 5f, 22f, 5f, 62f); lineTo(5f, 85f)
            quadTo(5f, 118f, 40f, 118f); close()
        }
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 0f, 0f, 118f, intArrayOf(mix(top, Color.WHITE, 0.15f), mix(top, bottom, 0.6f), mix(bottom, Color.BLACK, 0.3f)),
            floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(lid, p)
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = mix(top, Color.WHITE, 0.35f); p.alpha = 128
        c.drawPath(Path().apply { moveTo(30f, 60f); cubicTo(30f, 30f, 70f, 18f, 100f, 18f); lineTo(250f, 18f); cubicTo(280f, 18f, 320f, 30f, 320f, 60f) }, p)
        p.alpha = 255; p.style = Paint.Style.FILL
        p.color = mix(bottom, Color.BLACK, if (light) 0.15f else 0.45f)
        c.drawRoundRect(RectF(28f, 52f, 322f, 114f), 26f, 26f, p)
        p.color = mix(bottom, Color.BLACK, if (light) 0.05f else 0.2f)
        c.drawOval(RectF(42f, 64f, 182f, 108f), p)
        c.drawOval(RectF(168f, 64f, 308f, 108f), p)

        // Hinge
        p.color = mix(bottom, Color.BLACK, 0.45f)
        c.drawRoundRect(RectF(126f, 112f, 224f, 136f), 4f, 4f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = mix(top, bottom, 0.5f)
        c.drawLine(128f, 116f, 222f, 116f, p)
        p.style = Paint.Style.FILL

        // Base: rounded square with a glossy rim, and the tray inside
        p.shader = LinearGradient(0f, 128f, 0f, 428f, top, bottom, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(10f, 128f, 340f, 428f), 88f, 88f, p)
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = mix(top, Color.WHITE, 0.1f)
        c.drawRoundRect(RectF(10f, 128f, 340f, 428f), 88f, 88f, p)
        p.style = Paint.Style.FILL
        val tray = mix(top, bottom, 0.6f)
        p.color = tray
        c.drawRoundRect(RectF(24f, 142f, 326f, 414f), 74f, 74f, p)

        // The bean-shaped hollows the earbuds lie in (a little bigger than the buds, so a rim shows)
        val well = mix(bottom, Color.BLACK, if (light) 0.25f else 0.6f)
        for ((d, cx) in listOf(wellL to 103f, wellR to 248f)) {
            val h = 198f
            val w = h * d.intrinsicWidth / d.intrinsicHeight
            d.setTint(well)
            d.setBounds((cx - w / 2).toInt(), (253f - h / 2).toInt(), (cx + w / 2).toInt(), (253f + h / 2).toInt())
            d.draw(c)
        }

        // The tiny light inside the case, and the L and R tabs
        p.color = mix(tray, if (light) Color.BLACK else Color.WHITE, 0.3f)
        c.drawCircle(175f, 356f, 2.6f, p)
        val tab = mix(tray, if (light) Color.BLACK else Color.WHITE, 0.12f)
        val mark = mix(tray, if (light) Color.BLACK else Color.WHITE, 0.45f)
        p.textAlign = Paint.Align.CENTER; p.textSize = 14f; p.typeface = Typeface.DEFAULT
        for ((x, l) in listOf(142f to "L", 208f to "R")) {
            p.color = tab
            c.drawRoundRect(RectF(x - 13f, 368f, x + 13f, 394f), 8f, 8f, p)
            p.color = mark
            c.drawText(l, x, 386.5f, p)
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
                frame.addView(this, FrameLayout.LayoutParams((150 * s).toInt(), (185 * s).toInt()).apply {
                    leftMargin = (x * s).toInt(); topMargin = (160 * s).toInt()
                })
            }
            return Triple(frame, bud(false, 32f), bud(true, 168f))
        }
    }
}
