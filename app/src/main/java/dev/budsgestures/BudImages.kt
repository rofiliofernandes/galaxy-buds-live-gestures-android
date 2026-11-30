package dev.budsgestures

import android.content.Context
import android.widget.ImageView

/**
 * Realistic Galaxy Buds Live pictures (from the Galaxy Buds Client project, GPL-3.0),
 * picked to match the colour the buds report about themselves.
 */
object BudImages {

    /** Colour name for a Buds Live colour ID, as used in the drawable names. */
    fun colorName(id: Int): String = when (id) {
        279 -> "white"
        280 -> "bronze"
        281 -> "red"
        282 -> "blue"
        283 -> "thombrown"
        284 -> "grey"
        else -> "black"  // 278 and anything unknown
    }

    /** Galaxy Buds Client's rule: right bud's colour if it has one, otherwise the left's. */
    fun deviceColor(colorL: Int, colorR: Int): Int = if (colorR != 0) colorR else colorL

    fun drawable(colorId: Int, right: Boolean): Int = when (colorName(colorId)) {
        "white" -> if (right) R.drawable.budslive_white_1 else R.drawable.budslive_white_0
        "bronze" -> if (right) R.drawable.budslive_bronze_1 else R.drawable.budslive_bronze_0
        "red" -> if (right) R.drawable.budslive_red_1 else R.drawable.budslive_red_0
        "blue" -> if (right) R.drawable.budslive_blue_1 else R.drawable.budslive_blue_0
        "thombrown" -> if (right) R.drawable.budslive_thombrown_1 else R.drawable.budslive_thombrown_0
        "grey" -> if (right) R.drawable.budslive_grey_1 else R.drawable.budslive_grey_0
        else -> if (right) R.drawable.budslive_black_1 else R.drawable.budslive_black_0
    }

    /** An earbud picture [heightDp] tall. Call [show] to update colour and connected state. */
    fun view(ctx: Context, right: Boolean, heightDp: Int): ImageView = ImageView(ctx).apply {
        val d = ctx.resources.displayMetrics.density
        val h = (heightDp * d).toInt()
        layoutParams = android.widget.LinearLayout.LayoutParams((h * 195) / 240, h)
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = true
        show(this, right, true)
    }

    fun show(v: ImageView, right: Boolean, active: Boolean) {
        val res = drawable(deviceColor(Buds.colorL, Buds.colorR), right)
        if (v.tag != res) { v.setImageResource(res); v.tag = res }
        v.alpha = if (active) 1f else 0.3f
    }
}
