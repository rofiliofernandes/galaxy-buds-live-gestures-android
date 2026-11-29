package dev.budsgestures

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Detects a deliberate double nod ("yes yes") and double shake ("no no").
 * On Buds Live, nodding moves "pitch" and shaking moves "roll" (roll can wrap at +-pi).
 * Pure Kotlin, tested on the JVM; same algorithm as the Linux buds_gestures.py.
 */
class GestureDetector(
    nodThreshold: Double = 0.18,     // ~10 degrees
    shakeThreshold: Double = 0.35,   // ~20 degrees
    private val window: Double = 2.0,
    private val cooldown: Double = 1.5,
) {
    enum class Gesture { NOD, SHAKE }

    private val nod = Axis(nodThreshold, circular = false)
    private val shake = Axis(shakeThreshold, circular = true)
    private var lastT = Double.NaN
    private var blockedUntil = 0.0

    val nodDeviation get() = nod.dev
    val shakeDeviation get() = shake.dev

    fun setThresholds(nodT: Double, shakeT: Double) { nod.t = nodT; shake.t = shakeT }

    /** Feed one sample (t in seconds). Returns a gesture or null. */
    fun feed(t: Double, roll: Double, pitch: Double): Gesture? {
        val dt = if (lastT.isNaN()) 0.0 else (t - lastT).coerceAtLeast(0.0)
        lastT = t
        nod.update(t, pitch, dt, window)
        shake.update(t, roll, dt, window)
        if (t < blockedUntil) return null

        val result = when {
            nod.ready() && nod.strength() >= shake.strength() -> Gesture.NOD
            shake.ready() && shake.strength() >= nod.strength() -> Gesture.SHAKE
            else -> null
        }
        if (result != null) {
            nod.reset(); shake.reset()
            blockedUntil = t + cooldown
        }
        return result
    }

    private class Axis(var t: Double, val circular: Boolean) {
        private var base = Double.NaN
        private var prev = 0.0
        private var speed = 0.0
        private var dir = 0
        private val beats = ArrayDeque<Pair<Double, Int>>()
        private val peaks = ArrayDeque<Pair<Double, Double>>()
        var dev = 0.0

        private fun wrap(a: Double) = atan2(sin(a), cos(a))
        private fun diff(a: Double, b: Double) = if (circular) wrap(a - b) else a - b

        fun update(now: Double, value: Double, dt: Double, window: Double) {
            if (base.isNaN()) { base = value; prev = value; return }
            if (dt > 0) {
                val inst = abs(diff(value, prev)) / dt
                speed += (inst - speed) * min(1.0, dt / 0.15)
            }
            prev = value
            if (speed < 0.35) {
                base += diff(value, base) * min(1.0, dt / 0.8)
                if (circular) base = wrap(base)
            }
            dev = diff(value, base)

            if (dev > t && dir != 1) { dir = 1; beats.addLast(now to 1) }
            else if (dev < -t && dir != -1) { dir = -1; beats.addLast(now to -1) }
            else if (abs(dev) < t * 0.4) dir = 0

            peaks.addLast(now to abs(dev) / t)
            while (beats.isNotEmpty() && now - beats.first().first > window) beats.removeFirst()
            while (peaks.isNotEmpty() && now - peaks.first().first > window) peaks.removeFirst()
        }

        fun ready(): Boolean {
            val ups = beats.count { it.second > 0 }
            return ups >= 2 || beats.size - ups >= 2
        }

        fun strength() = peaks.maxOfOrNull { it.second } ?: 0.0
        fun reset() { beats.clear(); peaks.clear(); dir = 0 }
    }
}
