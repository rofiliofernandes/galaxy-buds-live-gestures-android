package dev.budsgestures

import java.io.File

/**
 * Battery history of both earbuds and the case, saved to a file, so you can see how each bud
 * drains over time (e.g. why one is empty while the other still has 30 %).
 * A new point is stored whenever a battery level or ear/case placement changes.
 */
object BatteryHistory {

    /** placement values: BudsProtocol.Placement ordinals (1 = in ear). */
    /** [pair] is the buds' name, e.g. "Galaxy Buds Live (0BAE)" ("" in points saved before it was kept). */
    data class Entry(val t: Long, val left: Int, val right: Int, val case: Int?, val placeL: Int, val placeR: Int, val pair: String = "")

    data class Stats(
        val wornHoursL: Double, val wornHoursR: Double,
        val perHourL: Double?, val perHourR: Double?,   // % used per hour in the ear (null = not enough data)
    )

    private const val KEEP_DAYS = 30L
    private const val WEARING = 1
    private val entries = ArrayList<Entry>()
    @Volatile private var file: File? = null

    fun init(dir: File) {
        if (file != null) return
        val f = File(dir, "battery.csv")
        file = f
        try {
            if (f.exists()) synchronized(entries) {
                val cutoff = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
                f.readLines().mapNotNull { parse(it) }.filter { it.t >= cutoff }.forEach { entries += it }
                // Rewrite without old points now and then
                if (entries.size < f.readLines().size) f.writeText(entries.joinToString("") { line(it) })
            }
        } catch (_: Exception) {}
    }

    /** Store a point if something changed (or every 10 minutes while connected). */
    fun record(left: Int, right: Int, case: Int?, placeL: Int, placeR: Int, pair: String = "", now: Long = System.currentTimeMillis()) {
        if (left < 0 || right < 0) return
        val e = Entry(now, left, right, case, placeL, placeR, pair.replace(Regex("[,\\r\\n]"), " "))
        synchronized(entries) {
            val last = entries.lastOrNull()
            if (last != null && last.pair == e.pair && last.left == left && last.right == right && last.placeL == placeL &&
                last.placeR == placeR && (last.case == case || case == null) && now - last.t < 600_000L) return
            entries += e
        }
        try { file?.appendText(line(e)) } catch (_: Exception) {}
    }

    /** The latest reading for [pair] (or any pair if none is saved for it). */
    fun last(pair: String = ""): Entry? = synchronized(entries) {
        entries.lastOrNull { pair.isNotEmpty() && it.pair == pair } ?: entries.lastOrNull()
    }

    fun since(ms: Long): List<Entry> = synchronized(entries) { entries.filter { it.t >= ms } }

    fun clear() {
        synchronized(entries) { entries.clear() }
        try { file?.writeText("") } catch (_: Exception) {}
    }

    fun csv(list: List<Entry>): String = "time_ms,left,right,case,left_placement,right_placement,pair\n" +
        list.joinToString("") { line(it) }

    private fun line(e: Entry) = "${e.t},${e.left},${e.right},${e.case ?: ""},${e.placeL},${e.placeR},${e.pair}\n"

    private fun parse(s: String): Entry? {
        val p = s.split(',')
        if (p.size < 6) return null
        return Entry(p[0].toLongOrNull() ?: return null, p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null,
            p[3].toIntOrNull(), p[4].toIntOrNull() ?: 0, p[5].toIntOrNull() ?: 0, p.getOrNull(6) ?: "")
    }

    /**
     * How fast each bud drains while in your ear: battery dropped between two points where the
     * bud was in the ear, divided by the time in the ear. Gaps over 30 min (app not running)
     * are skipped, and charging (going up) is ignored.
     */
    fun stats(list: List<Entry>): Stats {
        var wornL = 0L; var wornR = 0L; var dropL = 0; var dropR = 0
        for (i in 1 until list.size) {
            val a = list[i - 1]; val b = list[i]
            val dt = b.t - a.t
            if (dt <= 0 || dt > 30 * 60_000L || a.pair != b.pair) continue
            if (a.placeL == WEARING) { wornL += dt; dropL += maxOf(0, a.left - b.left) }
            if (a.placeR == WEARING) { wornR += dt; dropR += maxOf(0, a.right - b.right) }
        }
        val hL = wornL / 3_600_000.0; val hR = wornR / 3_600_000.0
        return Stats(hL, hR,
            if (hL >= 0.25) dropL / hL else null,
            if (hR >= 0.25) dropR / hR else null)
    }
}
