package dev.budsgestures

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Guesses that you've fallen asleep from how still your head is. Pure Kotlin, tested on the JVM.
 *
 * Even sitting still with a film, a head moves a few degrees every minute or so. Asleep it hardly
 * moves for many minutes, apart from the odd shift. So: asleep = head data for the whole window,
 * movement in at most one minute of it, and none lately. Only quick changes count as movement
 * (over [SPAN] s), so breathing, the readings' jitter and slow sensor drift don't.
 */
class SleepDetector {
    companion object {
        const val STEP = 0.5       // s: readings are averaged over this long
        const val SPAN = 2.0       // s: turning this much apart…
        const val MOVE = 0.06      // …by more than this (rad, ~3.5°) is a movement
        const val GAP = 5.0        // s without readings: start again
        const val QUIET = 300.0    // s with no movement at all, at the end (or half the window)
    }

    private var start = Double.NaN
    private var last = Double.NaN
    private var lastMove = Double.NEGATIVE_INFINITY
    private val movedMinutes = ArrayDeque<Long>()
    private val sum = DoubleArray(4)
    private var stepStart = 0.0
    private val steps = ArrayDeque<Pair<Double, DoubleArray>>()

    /** You're clearly awake (a tap, a gesture, a call, nothing playing): start counting again. */
    @Synchronized fun reset() {
        start = Double.NaN; last = Double.NaN; lastMove = Double.NEGATIVE_INFINITY
        movedMinutes.clear(); steps.clear(); sum.fill(0.0)
    }

    /** One orientation reading (any order of components), t in seconds. */
    @Synchronized fun feed(t: Double, a: Double, b: Double, c: Double, d: Double) {
        if (!last.isNaN() && (t - last > GAP || t < last)) reset()
        if (start.isNaN()) { start = t; stepStart = t }
        last = t
        val q = doubleArrayOf(a, b, c, d)
        val sign = if (dot(sum, q) < 0) -1.0 else 1.0     // q and -q are the same orientation
        for (i in 0..3) sum[i] += sign * q[i]
        if (t - stepStart < STEP) return
        val n = sqrt(dot(sum, sum))
        val mean = DoubleArray(4) { if (n > 1e-9) sum[it] / n else q[it] }
        sum.fill(0.0); stepStart = t
        steps.addLast(t to mean)
        while (t - steps.first().first > SPAN + STEP / 2) steps.removeFirst()
        if (2 * acos(abs(dot(steps.first().second, mean)).coerceAtMost(1.0)) > MOVE) {
            lastMove = t
            val minute = (t / 60).toLong()
            if (movedMinutes.lastOrNull() != minute) movedMinutes.addLast(minute)
        }
    }

    /** True once you've hardly moved for [minutes]. */
    @Synchronized fun asleep(minutes: Int): Boolean {
        val window = minutes * 60.0
        if (start.isNaN() || last - start < window) return false
        while (movedMinutes.isNotEmpty() && (movedMinutes.first() + 1) * 60.0 < last - window) movedMinutes.removeFirst()
        // one shift can straddle two minutes
        val once = movedMinutes.isEmpty() || movedMinutes.last() - movedMinutes.first() <= 1
        return once && last - lastMove >= minOf(QUIET, window / 2)
    }

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]
}
