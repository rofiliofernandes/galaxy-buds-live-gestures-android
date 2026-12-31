package dev.budsgestures

/** The widget's layouts, each for spaces of at least [w] × [h] dp. Pure Kotlin, tested on the JVM. */
enum class WidgetSize(val w: Int, val h: Int) {
    SMALL(40, 40),          // 1×1 and narrow: three rows
    TALL(40, 190),          // narrow and tall: rows and buttons
    STRIP(110, 40),         // one row high
    STRIP_BUTTONS(220, 40), // one row high and wide
    SQUARE(110, 120),       // 2×2
    WIDE(270, 100),         // 4×2
    BIG(170, 220);          // 3×3 and up

    companion object {
        /** The largest one that fits, as Android 12+ picks for itself. */
        fun of(width: Int, height: Int): WidgetSize =
            entries.filter { it.w <= width && it.h <= height }.maxByOrNull { it.w * it.h } ?: SMALL
    }
}

/** How long ago the buds were connected, in words. */
fun lastConnectedText(msAgo: Long): String {
    fun n(k: Long, unit: String) = "Last connected $k $unit${if (k == 1L) "" else "s"} ago"
    val min = msAgo / 60_000
    return when {
        min < 1 -> "Last connected just now"
        min < 60 -> "Last connected $min min ago"
        min < 24 * 60 -> n(min / 60, "hour")
        else -> n(min / (24 * 60), "day")
    }
}
