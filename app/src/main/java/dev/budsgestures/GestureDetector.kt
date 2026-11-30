package dev.budsgestures

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Detects head gestures from the Buds' orientation quaternion. Pure Kotlin, tested on the JVM.
 *
 * Measured on the user's Buds Live (screenshots of nods, turns and tilts), head movements are
 * rotations about three distinct axes in the earbud's sensor frame:
 *   turn (shake) ≈ X axis, nod ≈ diagonal in Y/Z, tilt (ear to shoulder) ≈ another Y/Z diagonal.
 * So we measure the rotation since the "resting" pose and project it onto those head axes,
 * which keeps nods, shakes and tilts apart (the app's roll/pitch values mix them).
 *
 * Modes:
 *  SINGLE  (call ringing): one quick nod (down & back) or one quick shake (swing each way)
 *  DOUBLE  (music):        two nods / two shakes
 *  IN_CALL (during call):  only "tilt head left and hold": TILT_TICK at 1 s and 2 s,
 *                          TILT_HANGUP at 3 s, TILT_CANCEL if you straighten up early
 */
class GestureDetector(
    nodThreshold: Double = 0.18,     // ~10°
    shakeThreshold: Double = 0.35,   // ~20°
    private val tiltThreshold: Double = 0.30,   // ~17° deliberate tilt (casual listening tilt is smaller)
    private val hangUpSeconds: Int = 3,         // hold the tilt this long to hang up
    private val maxTilt: Double = 0.96,         // ~55°: beyond this it's rolling over (e.g. in bed), not a head tilt
    private val window: Double = 2.0,
    private val cooldown: Double = 1.5,
) {
    enum class Gesture { NOD, SHAKE, TILT_TICK, TILT_HANGUP, TILT_CANCEL }
    enum class Mode { SINGLE, DOUBLE, IN_CALL }

    companion object {
        // Head axes in the sensor frame, from the user's measurements, made mutually
        // perpendicular (real head axes are), starting from the cleanest one (turn).
        val TURN_LEFT = norm(doubleArrayOf(-1.0, 0.05, 0.0))
        val NOD_DOWN = perpendicular(norm(doubleArrayOf(-0.18, 0.86, -0.47)), TURN_LEFT)
        val TILT_LEFT = perpendicular(perpendicular(norm(doubleArrayOf(-0.20, 0.54, 0.80)), TURN_LEFT), NOD_DOWN)

        private fun perpendicular(v: DoubleArray, to: DoubleArray): DoubleArray {
            val d = dot(v, to)
            return norm(DoubleArray(3) { v[it] - d * to[it] })
        }

        fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        fun norm(v: DoubleArray): DoubleArray { val n = sqrt(dot(v, v)); return DoubleArray(3) { v[it] / n } }
    }

    private val nod = Axis(nodThreshold)
    private val shake = Axis(shakeThreshold)
    private var lastT = Double.NaN
    private var blockedUntil = 0.0

    // Quaternions as (w, x, y, z)
    private var fastBase: DoubleArray? = null   // follows posture quickly when still (for nods/shakes)
    private var slowBase: DoubleArray? = null   // follows slowly (so a held tilt stays measurable)
    private var prevQ: DoubleArray? = null
    private var speed = 0.0

    private var tiltSince = Double.NaN
    private var lastUntilted = Double.NEGATIVE_INFINITY
    private var ticks = 0

    /** Whole seconds the hang-up tilt has been held (0 when not tilting). */
    val tiltSeconds get() = ticks

    val nodDeviation get() = nod.dev
    val shakeDeviation get() = shake.dev
    var tiltAngle = 0.0
        private set

    fun setThresholds(nodT: Double, shakeT: Double) { nod.t = nodT; shake.t = shakeT }

    /** Feed one orientation sample (x, y, z, w as sent by the buds), t in seconds. */
    fun feed(t: Double, x: Double, y: Double, z: Double, w: Double, mode: Mode = Mode.DOUBLE): Gesture? {
        val q = normQ(doubleArrayOf(w, x, y, z))
        val dt = if (lastT.isNaN()) 0.0 else (t - lastT).coerceAtLeast(0.0)
        lastT = t

        if (fastBase == null) { fastBase = q; slowBase = q; prevQ = q; return null }

        // Angular speed (rad/s), smoothed
        if (dt > 0) {
            val inst = angle(rel(prevQ!!, q)) / dt
            speed += (inst - speed) * min(1.0, dt / 0.15)
        }
        prevQ = q

        if (speed < 0.35) {
            fastBase = toward(fastBase!!, q, min(1.0, dt / 0.8))
            slowBase = toward(slowBase!!, q, min(1.0, dt / 8.0))
        }

        val r = rotVec(rel(fastBase!!, q))
        nod.update(t, dot(r, NOD_DOWN), window)
        shake.update(t, dot(r, TURN_LEFT), window)
        tiltAngle = dot(rotVec(rel(slowBase!!, q)), TILT_LEFT)

        if (t < blockedUntil) return null

        return when (mode) {
            Mode.IN_CALL -> inCall(t)
            Mode.SINGLE, Mode.DOUBLE -> {
                val single = mode == Mode.SINGLE
                // A tilt must never count as a nod: skip while the head is clearly tilted.
                val tilted = abs(tiltAngle) > tiltThreshold * 0.8
                // Music needs two clear, quick gestures: two nods that each go down and come
                // straight back, or a shake that swings left-right-left (or right-left-right).
                // Slow posture changes, chewing or looking around don't add up to that.
                val nodReady = !tilted && (if (single) nod.quickReturns(t) >= 1 else nod.quickReturnsInWindow() >= 2)
                val shakeReady = if (single) shake.quickBothWays(t) else shake.alternatingSwings() >= 3
                when {
                    nodReady && nod.strength() >= shake.strength() -> fire(t, Gesture.NOD)
                    shakeReady && shake.strength() >= nod.strength() -> fire(t, Gesture.SHAKE)
                    else -> null
                }
            }
        }
    }

    private fun inCall(t: Double): Gesture? {
        if (tiltAngle < tiltThreshold * 0.4) lastUntilted = t

        // Rolling onto your side turns the head ~90° – far more than a tilt toward the shoulder.
        if (tiltAngle > maxTilt) {
            val hadTicks = ticks > 0
            tiltSince = Double.NaN; ticks = 0
            lastUntilted = Double.NEGATIVE_INFINITY   // must come back to upright before it can start again
            return if (hadTicks) Gesture.TILT_CANCEL else null
        }

        if (tiltSince.isNaN()) {
            // Start only on a deliberate move INTO a left tilt (not a slow drift or a posture
            // you've been in for a while).
            if (tiltAngle > tiltThreshold && t - lastUntilted <= 1.0) { tiltSince = t; ticks = 0 }
            return null
        }

        // Straightened up (some tolerance so small wobbles don't cancel)
        if (tiltAngle < tiltThreshold * 0.7) {
            val hadTicks = ticks > 0
            tiltSince = Double.NaN; ticks = 0
            return if (hadTicks) Gesture.TILT_CANCEL else null
        }

        val held = ((t - tiltSince) + 1e-6).toInt()
        if (held > ticks) {
            ticks = held
            if (ticks >= hangUpSeconds) {
                tiltSince = Double.NaN; ticks = 0
                lastUntilted = Double.NEGATIVE_INFINITY   // must straighten up before it can start again
                return fire(t, Gesture.TILT_HANGUP)
            }
            return Gesture.TILT_TICK
        }
        return null
    }

    private fun fire(t: Double, g: Gesture): Gesture {
        nod.reset(); shake.reset()
        blockedUntil = t + cooldown
        return g
    }

    // ------------------------------------------------------------ quaternion helpers (w, x, y, z)

    private fun normQ(q: DoubleArray): DoubleArray {
        val n = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        return DoubleArray(4) { q[it] / n }
    }

    private fun mul(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3],
        a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2],
        a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1],
        a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0],
    )

    private fun conj(a: DoubleArray) = doubleArrayOf(a[0], -a[1], -a[2], -a[3])

    /** Rotation from [base] to [q], expressed in the earbud's own frame (shortest way). */
    private fun rel(base: DoubleArray, q: DoubleArray): DoubleArray {
        val d = mul(conj(base), q)
        return if (d[0] < 0) DoubleArray(4) { -d[it] } else d
    }

    private fun angle(d: DoubleArray) = 2 * acos(d[0].coerceIn(-1.0, 1.0))

    /** Rotation vector (axis × angle, radians). */
    private fun rotVec(d: DoubleArray): DoubleArray {
        val s = sqrt(d[1] * d[1] + d[2] * d[2] + d[3] * d[3])
        if (s < 1e-9) return doubleArrayOf(0.0, 0.0, 0.0)
        val a = angle(d)
        return doubleArrayOf(d[1] / s * a, d[2] / s * a, d[3] / s * a)
    }

    /** Move [a] a fraction [k] toward [b] (normalised linear blend, fine for small steps). */
    private fun toward(a: DoubleArray, b: DoubleArray, k: Double): DoubleArray {
        val sign = if (a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3] < 0) -1.0 else 1.0
        return normQ(DoubleArray(4) { a[it] + (sign * b[it] - a[it]) * k })
    }

    // ------------------------------------------------------------ per-axis swing counting

    private class Axis(var t: Double) {
        private var dir = 0
        private var excursionStart = 0.0
        private val beats = ArrayDeque<Pair<Double, Int>>()
        private val returns = ArrayDeque<Double>()
        private val peaks = ArrayDeque<Pair<Double, Double>>()
        var dev = 0.0

        fun update(now: Double, value: Double, window: Double) {
            dev = value
            if (dev > t && dir != 1) {
                if (dir == 0) excursionStart = now
                dir = 1; beats.addLast(now to 1)
            } else if (dev < -t && dir != -1) {
                if (dir == 0) excursionStart = now
                dir = -1; beats.addLast(now to -1)
            } else if (abs(dev) < t * 0.4 && dir != 0) {
                if (now - excursionStart <= 0.9) returns.addLast(now)
                dir = 0
            }
            peaks.addLast(now to abs(dev) / t)
            while (beats.isNotEmpty() && now - beats.first().first > window) beats.removeFirst()
            while (returns.isNotEmpty() && now - returns.first() > window) returns.removeFirst()
            while (peaks.isNotEmpty() && now - peaks.first().first > window) peaks.removeFirst()
        }

        fun quickReturnsInWindow() = returns.size
        /** Longest run of swings that each go the opposite way to the one before. */
        fun alternatingSwings(): Int {
            var best = 0; var run = 0; var last = 0
            for ((_, d) in beats) { run = if (d == -last) run + 1 else 1; last = d; best = maxOf(best, run) }
            return best
        }
        fun quickReturns(now: Double) = returns.count { now - it <= 0.5 }
        fun quickBothWays(now: Double): Boolean {
            val recent = beats.filter { now - it.first <= 1.0 }
            return recent.any { it.second > 0 } && recent.any { it.second < 0 }
        }
        fun strength() = peaks.maxOfOrNull { it.second } ?: 0.0
        fun reset() { beats.clear(); returns.clear(); peaks.clear(); dir = 0 }
    }
}
