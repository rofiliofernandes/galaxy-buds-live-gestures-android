package dev.budsgestures

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.min
import kotlin.math.atan2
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
 *  SINGLE: one quick nod (down & back) or a shake (quick, even swings: left-right-left and back)
 *  DOUBLE: two nods / a longer shake
 *  IN_CALL (during call):  nothing (the "tilt left and hold to hang up" gesture was removed, 23 Dec)
 */
class GestureDetector(
    val nodThreshold: Double = 0.18,     // ~10°
    val shakeThreshold: Double = 0.35,   // ~20°
    private val tiltThreshold: Double = 0.20,   // ~11°: below this a tilt doesn't block nods
    private val window: Double = 2.0,
    private val cooldown: Double = 1.5,
) {
    enum class Gesture { NOD, SHAKE }
    enum class Mode { SINGLE, DOUBLE, IN_CALL }

    companion object {
        const val SPEED_SPAN = 0.15      // seconds
        const val SWITCH_PAUSE = 0.4     // s after a gesture before the other one can count
        const val SPIN_SECONDS = 8.0     // the sensor must keep turning for this long (turning round while walking takes a few seconds; the fault lasts minutes)…
        const val SPIN_PER_SECOND = 0.5  // …at least this much (rad) every second, same way
        const val BIG_TURN = 0.3            // turning the head this far (rad, ~17°) is looking round…
        const val AFTER_TURN = 1.0          // …and nods don't count for this long after
        const val AFTER_TURN_TWICE = 0.6    // …or this long when it takes two nods, which looking round doesn't make
        const val PAIR_GAP = 1.0            // s at most between two nods that belong together
        const val PAIR_RATIO = 2.0          // the deeper one at most this much deeper
        const val STEADY_RATE_SECONDS = 1.5  // steady turning: the average rate over about this long…
        const val STEADY_MIN = 0.2           // …beyond this (rad/s) moves the resting pose along (fully from twice this)
        const val DRIFT_WINDOW = 4.0     // seconds
        const val BACK = 0.35            // a nod is over once this much of its depth is left (walking bobs the head)
        const val ONE_NOD = 0.38         // s: a single nod is this quick (a glance down lasts longer)…
        const val DEEPER = 0.4           // …plus this much per rad: the user's own deep nods (0.95 rad) take 0.65 s
        const val CALM_NOD = 0.6         // × the nod's own depth: bobbing less than this before it is calm
        const val CALM_CALL = 0.4        // s of calm that will do while a call rings: answering must stay easy
        const val SLOW_NOD = 1.6         // s: a nod too slow to count alone still answers a call…
        const val SLOW_PAIR = 3.5        // …if you nod again within this long
        const val PACE_RATIO = 2.0       // a shake's swings are even: pace and size change at most this much
        const val SIZE_RATIO = 3.0
        const val PATH_SECONDS = 3.0     // how much of the head's path is remembered
        const val SWING_GAP = 0.46       // s at most from the middle of one swing to the middle of the next
        const val CALM_TURN = 0.3       // rad: turning less than this is calm (walking sways the head a little)
        const val CALM_SECONDS = 0.8     // a nod on purpose starts from a head that was still this long
        // Head axes in the sensor frame, from the user's measurements, made mutually
        // perpendicular (real head axes are), starting from the cleanest one (turn).
        val TURN_LEFT = norm(doubleArrayOf(-1.0, 0.05, 0.0))
        val NOD_DOWN = perpendicular(norm(doubleArrayOf(-0.18, 0.86, -0.47)), TURN_LEFT)
        val TILT_LEFT = perpendicular(perpendicular(norm(doubleArrayOf(-0.20, 0.54, 0.80)), TURN_LEFT), NOD_DOWN)

        fun cross(a: DoubleArray, b: DoubleArray) = norm(doubleArrayOf(
            a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]))

        /** Main direction of a back-and-forth movement; the sign follows the first big movement. */
        private fun dominant(rots: List<DoubleArray>, minAngle: Double): DoubleArray? {
            val big = rots.filter { sqrt(dot(it, it)) > minAngle }
            if (big.size < 3) return null
            val first = big.first()
            val sum = DoubleArray(3)
            for (v in big) { val sgn = if (dot(v, first) >= 0) 1.0 else -1.0; for (i in 0..2) sum[i] += sgn * v[i] }
            return if (sqrt(dot(sum, sum)) < 1e-6) null else norm(sum)
        }

        /**
         * Head axes from a calibration recording: rotation vectors (earbud frame, from the
         * resting pose) while turning left & back, nodding down & back, and holding a left tilt.
         * Returns (turn left, nod down, tilt left), mutually perpendicular, or null if a step
         * was too small to measure.
         */
        fun calibrate(turns: List<DoubleArray>, nods: List<DoubleArray>, tilt: List<DoubleArray>): Triple<DoubleArray, DoubleArray, DoubleArray>? {
            val turn = dominant(turns, 0.25) ?: return null
            val nodRaw = dominant(nods, 0.12) ?: return null
            val tiltRaw = dominant(tilt, 0.15) ?: return null
            val nod = perpendicular(nodRaw, turn)
            val c = cross(turn, nod)
            val tl = if (dot(c, tiltRaw) >= 0) c else DoubleArray(3) { -c[it] }
            // Sanity: the three movements must really have been different
            if (abs(dot(nodRaw, turn)) > 0.7 || abs(dot(tiltRaw, nod)) > 0.8) return null
            return Triple(turn, nod, tl)
        }

        private fun perpendicular(v: DoubleArray, to: DoubleArray): DoubleArray {
            val d = dot(v, to)
            return norm(DoubleArray(3) { v[it] - d * to[it] })
        }

        fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

        /** World up (the buds' gravity-based y axis) in the earbud's frame, for orientation q (w, x, y, z). */
        fun upOf(q: DoubleArray): DoubleArray {
            val (w, x, y, z) = q.toList()
            // R(q)ᵀ · (0, 1, 0): the second row of the rotation matrix
            return norm(doubleArrayOf(2 * (x * y + w * z), 1 - 2 * (x * x + z * z), 2 * (y * z - w * x)))
        }
        fun norm(v: DoubleArray): DoubleArray { val n = sqrt(dot(v, v)); return DoubleArray(3) { v[it] / n } }
    }

    // Head axes in the earbud's frame. The defaults were measured on one earbud; another earbud
    // (e.g. the other pair, or the right bud sending the data) sits at a different angle, so
    // the axes would be wrong and gestures would never be seen. So:
    //  - after calibration, the user's own measured axes are used;
    //  - otherwise, if the default turn axis doesn't match "up" (from the buds' gravity-based
    //    orientation) the defaults clearly don't fit this earbud, and we fall back to up for
    //    turning and the horizontal plane for nod/tilt, so at least shakes and nods work.
    private var calibrated: Triple<DoubleArray, DoubleArray, DoubleArray>? = null
    private var upAxis = TURN_LEFT
    private var nodAxis = NOD_DOWN
    private var tiltAxis = TILT_LEFT

    /** True while the built-in axes don't fit this earbud (calibration recommended). */
    var defaultsDontFit = false
        private set

    /** Use calibrated turn-left / nod-down / tilt-left axes (earbud frame), or null for automatic. */
    fun setHeadAxes(axes: Triple<DoubleArray, DoubleArray, DoubleArray>?) { calibrated = axes }

    /** World "up" in the earbud's frame for orientation q (w, x, y, z). */
    private fun upInBud(q: DoubleArray): DoubleArray {
        val v = mul(mul(conj(q), doubleArrayOf(0.0, 0.0, 1.0, 0.0)), q)
        return norm(doubleArrayOf(v[1], v[2], v[3]))
    }

    private fun updateAxes(base: DoubleArray) {
        calibrated?.let { (t, n, l) -> upAxis = t; nodAxis = n; tiltAxis = l; defaultsDontFit = false; return }
        val up = upInBud(base)
        builtInFit = dot(up, TURN_LEFT)
        if (builtInFit > 0.80) {          // within ~35°: the defaults fit this earbud
            upAxis = TURN_LEFT; nodAxis = NOD_DOWN; tiltAxis = TILT_LEFT; defaultsDontFit = false
            return
        }
        defaultsDontFit = true
        upAxis = up
        nodAxis = perpendicular(NOD_DOWN, up)
        val c = cross(up, nodAxis)
        tiltAxis = if (dot(c, TILT_LEFT) >= 0) c else DoubleArray(3) { -c[it] }
    }

    /** Rotation (axis × angle) from [from] to [to], in the earbud's frame. Both (w, x, y, z). */
    fun rotationBetween(from: DoubleArray, to: DoubleArray) = rotVec(rel(from, to))

    /** The current orientation (w, x, y, z), or null before the first sample. */
    val orientation: DoubleArray? get() = prevQ
    /** World up in the earbud's frame for the current resting pose. */
    val up: DoubleArray get() = upAxis

    /** Which head axes are in use: "calibrated", "built-in" or "automatic (built-in don't fit)". */
    val axesSource: String get() = when { calibrated != null -> "calibrated"; defaultsDontFit -> "automatic"; else -> "built-in" }

    /** How well the built-in turn axis matches this earbud's "up" (1 = perfectly), for the log. */
    var builtInFit = 1.0
        private set

    /** How many nods count as one gesture: 1, 2, 0 = ignore nods, or null to go by the mode. */
    @Volatile var nodCount: Int? = null

    private val nod = Axis(nodThreshold)
    private val shake = Axis(shakeThreshold)
    private var lastT = Double.NaN
    private var blockedUntil = 0.0
    private var driftBlockedUntil = 0.0

    // Quaternions as (w, x, y, z)
    private var fastBase: DoubleArray? = null   // follows posture quickly when still (for nods/shakes)
    private var slowBase: DoubleArray? = null   // follows slowly (so a held tilt stays measurable)
    private var prevQ: DoubleArray? = null
    private var speed = 0.0
    private val history = ArrayDeque<Pair<Double, DoubleArray>>()
    /** Left tilt measured from truly upright, using gravity (NaN when "upright" isn't known).
     *  The tilt above is measured from the resting pose, which follows your posture – so after
     *  leaning right for a while, straightening up looked like a left tilt and hung up. */
    var absTilt = Double.NaN
        private set

    private fun absoluteTilt(q: DoubleArray): Double {
        val nowUp = upInBud(q)
        // Without a calibrated upright pose, learn your usual posture slowly (over about five
        // minutes), and not while you're holding a tilt.
        learnedUp = learnedUp?.let { if (holdingTiltNow) it else norm(DoubleArray(3) { k -> it[k] + (nowUp[k] - it[k]) * min(1.0, lastDt / 300.0) }) } ?: nowUp
        // The saved upright only counts while it agrees with this session: with one pair the
        // buds' idea of "up" changed between connections and it read 180° off, which blocked
        // every hang-up. Then use the posture learned in this session instead.
        fun angle(a: DoubleArray, b: DoubleArray) = kotlin.math.acos(dot(norm(a), norm(b)).coerceIn(-1.0, 1.0))
        val learned = learnedUp!!
        val refUp = uprightUp?.takeIf { angle(it, learned) < 0.6 } ?: learned
        // Only the part of the rotation around the tilt axis counts (looking up/down, or the
        // neck's turn axis leaning forward, doesn't), so project both onto the plane across it.
        val l = norm(tiltAxis)
        fun flat(v: DoubleArray) = dot(v, l).let { k -> DoubleArray(3) { v[it] - k * l[it] } }
        val ref = flat(refUp); val now = flat(nowUp)
        // tilting the head left by θ about the tilt axis turns "up" (seen from the bud) by −θ
        // (raw cross product – the shared cross() normalises, which would lose the angle)
        val c = doubleArrayOf(ref[1] * now[2] - ref[2] * now[1], ref[2] * now[0] - ref[0] * now[2], ref[0] * now[1] - ref[1] * now[0])
        return -atan2(dot(c, l), dot(ref, now))
    }

    // ------------------------------------------------------------ steady turning
    //
    // While walking, the buds report the head turning steadily one way for seconds at a time
    // (body turning along the path, or the sensor drifting): 1–2 rad in the 9 Dec log, so
    // almost every shake was "only one way" and nods "came back too slowly". The average
    // turning rate over the last ~1.5 s is followed, and when it's clearly more than a still
    // head, the resting pose turns along with it. Nods and shakes go there and back, so they
    // hardly move the average.

    private val rate = DoubleArray(3)
    private val steady = DoubleArray(3)
    private var steadyRate = 0.0
    /** How long the head has kept turning the same way (walking along a bend, or sensor drift). */
    private var steadyFor = 0.0
    private val steadyDir = DoubleArray(3)

    private fun followSteadyTurn(d: DoubleArray, dt: Double) {
        if (dt <= 0.0 || dt > 0.3) { rate.fill(0.0); steady.fill(0.0); steadyRate = 0.0; steadyFor = 0.0; return }
        val k = min(1.0, dt / STEADY_RATE_SECONDS)
        for (i in 0..2) rate[i] += (d[i] / dt - rate[i]) * k
        val m = sqrt(dot(rate, rate))
        steadyRate = m
        // same way as a second ago? (looking left then right to cross a road isn't)
        if (m > STEADY_MIN && dot(rate, steadyDir) > 0.7 * m * sqrt(dot(steadyDir, steadyDir))) steadyFor += dt
        else if (m <= STEADY_MIN) steadyFor = 0.0
        else { steadyFor = 0.0; for (i in 0..2) steadyDir[i] = rate[i] }
        for (i in 0..2) steadyDir[i] += (rate[i] - steadyDir[i]) * min(1.0, dt / 1.0)
        // all of it once clearly turning (a still head's jitter and a nod's average stay below)
        val f = ((m - STEADY_MIN) / STEADY_MIN).coerceIn(0.0, 1.0)
        for (i in 0..2) steady[i] = rate[i] * f
    }

    private fun expQ(v: DoubleArray): DoubleArray {
        val a = sqrt(dot(v, v))
        if (a < 1e-12) return doubleArrayOf(1.0, 0.0, 0.0, 0.0)
        val s = kotlin.math.sin(a / 2) / a
        return doubleArrayOf(kotlin.math.cos(a / 2), v[0] * s, v[1] * s, v[2] * s)
    }

    // ------------------------------------------------------------ looking around isn't a gesture
    //
    // Looking round while walking or driving dips and lifts the head too. In the 23 Dec log every
    // stray nod (10 of 10, each able to start paused music) came within about 2 s of a big turn
    // of the head. A nod on purpose starts facing forward.

    /** Set by the service when no call is ringing: answering a call must never be held back. */
    @Volatile var ignoreAfterTurn = false
    private var lastBigTurn = Double.NEGATIVE_INFINITY
    private fun justTurned(t: Double) = ignoreAfterTurn && t - lastBigTurn < (if (nodCount == 2) AFTER_TURN_TWICE else AFTER_TURN)

    private var settleUntil = 0.0
    @Volatile private var touchPending = false

    /** The buds reported a touch: the bud may have moved in the ear. */
    fun touched() { touchPending = true }

    private var uprightUp: DoubleArray? = null
    private var learnedUp: DoubleArray? = null
    private var holdingTiltNow = false
    private var partTiltSince = Double.NaN
    private var freshUntil = 0.0
    private var lastDt = 0.0

    /** "Up" in the earbud's frame while the head was upright (recorded during calibration). */
    fun setUpright(up: DoubleArray?) { uprightUp = up }

    private var tiltNow = 0.0     // tilt relative to the quick resting pose (like nod / turn)

    val nodDeviation get() = nod.dev
    val shakeDeviation get() = shake.dev
    var tiltAngle = 0.0
        private set

    fun setThresholds(nodT: Double, shakeT: Double) { nod.t = nodT; shake.t = shakeT }

    /** Swings in a row that make a shake: 4 is left-right-left and back to the middle. */
    @Volatile var shakeSwings = 4


    /** Feed one orientation sample (x, y, z, w as sent by the buds), t in seconds. */
    // ------------------------------------------------------------ sensor drift
    //
    // Sometimes the buds' orientation keeps turning on its own at 50–100 °/s while the head is
    // still (seen in the user's recordings), and the rate and direction wander, so it can't be
    // subtracted reliably. A head can't keep rotating the same way for long, so when the net
    // rotation over the last few seconds is more than ~¾ of a turn, the data is ignored until
    // it settles, and the app tells the user how to reset the buds.

    private val deltas = ArrayDeque<Pair<Double, DoubleArray>>()
    private val net = DoubleArray(3)
    private var prevRaw: DoubleArray? = null

    /** True while the buds' motion sensor is drifting (no gestures are detected then). */
    var drifting = false
        private set

    /** Net rotation over the last few seconds, radians (for the log). */
    val driftAmount get() = spinAmount

    // A spinning sensor keeps turning the same way, second after second. Adding up every small
    // movement (as before) also added up hard head-shaking – especially mixed with nodding – and
    // paused gestures exactly while you were trying them. Now: the turn over each of the last
    // few seconds must be big and keep the same direction.
    private val spinSamples = ArrayDeque<Pair<Double, DoubleArray>>()
    private var spinAmount = 0.0
    private var spinStarting = false

    private fun checkDrift(t: Double, raw: DoubleArray) {
        prevRaw = raw
        spinSamples.addLast(t to raw)
        while (spinSamples.size > 2 && t - spinSamples.first().first > SPIN_SECONDS + 1.5) spinSamples.removeFirst()
        fun at(s: Double): DoubleArray? = spinSamples.lastOrNull { it.first <= t - s }?.second
        val steps = (0 until SPIN_SECONDS.toInt()).map { k ->
            val a = at(k + 1.0); val b = at(k.toDouble())
            if (a == null || b == null) null else rotVec(rel(a, b))
        }
        val latest = steps.firstOrNull()?.let { sqrt(dot(it, it)) } ?: 0.0
        spinAmount = steps.filterNotNull().sumOf { sqrt(dot(it, it)) }
        val spinning = steps.all { it != null && sqrt(dot(it, it)) > SPIN_PER_SECOND } &&
            steps.zipWithNext().all { (x, y) -> dot(norm(x!!), norm(y!!)) > 0.5 }
        spinStarting = steps.take(2).all { it != null && sqrt(dot(it, it)) > SPIN_PER_SECOND } &&
            steps[0] != null && steps.getOrNull(1) != null && dot(norm(steps[0]!!), norm(steps[1]!!)) > 0.5
        if (!drifting && spinning) drifting = true
        else if (drifting && latest < SPIN_PER_SECOND * 0.5) drifting = false
    }

    fun feed(t: Double, x: Double, y: Double, z: Double, w: Double, mode: Mode = Mode.DOUBLE): Gesture? {
        val dt = if (lastT.isNaN()) 0.0 else (t - lastT).coerceAtLeast(0.0)
        lastT = t
        val q = normQ(doubleArrayOf(w, x, y, z))
        checkDrift(t, q)
        if (drifting) {
            why("the sensor was spinning")
            // Start afresh once it settles: nothing measured during the drift counts
            fastBase = q; slowBase = q; prevQ = q; speed = 0.0; history.clear()
            rate.fill(0.0); steady.fill(0.0); steadyRate = 0.0; steadyFor = 0.0
            nod.reset(); shake.reset()
            nod.update(t, 0.0, window); shake.update(t, 0.0, window); tiltAngle = 0.0
            settleUntil = t + 3.0   // the sensor jumps about for a moment after a spin
            return null
        }

        if (fastBase == null) { fastBase = q; slowBase = q; prevQ = q; return null }

        // No samples for a while: the buds reconnected or the sensor restarted, and its idea of
        // "straight" can come back shifted (0.45 rad on 10 Dec, which hung a call up with the
        // head straight). Start measuring from here, and for the next few seconds follow any
        // slow creep while the sensor settles – but not a quick, deliberate tilt (ignoring
        // everything for 4 s lost tilts made right after a practice or call started).
        if (dt > 1.0) {
            fastBase = q; slowBase = q; prevQ = q; speed = 0.0; history.clear()
            rate.fill(0.0); steady.fill(0.0); steadyRate = 0.0; steadyFor = 0.0
            tiltAngle = 0.0; partTiltSince = Double.NaN
            nod.reset(); shake.reset()
            freshUntil = t + 4.0
            return null
        }

        // Touching a bud (or the sensor just after a spin) moves the bud itself, which looks
        // like a head tilt. Take the new position as the resting pose once it has settled.
        if (touchPending) {
            touchPending = false
            settleUntil = maxOf(settleUntil, t + 1.0)
        }
        if (t < settleUntil) {
            why("settling after a touch")
            fastBase = q; slowBase = q; prevQ = q; speed = 0.0; history.clear()
            rate.fill(0.0); steady.fill(0.0); steadyRate = 0.0; steadyFor = 0.0
            nod.reset(); shake.reset()
            nod.update(t, 0.0, window); shake.update(t, 0.0, window); tiltAngle = 0.0
            return null
        }

        // Angular speed (rad/s). The buds' samples jitter by ~1° from one to the next (they seem
        // to alternate between two slightly different readings), which at 50 samples/s looks
        // like 0.7 rad/s of "movement" even when perfectly still. So measure the speed over
        // the last ~150 ms instead of between neighbouring samples: jitter cancels out there.
        val moved = rotVec(rel(prevQ!!, q))
        followSteadyTurn(moved, dt)
        val own = if (steadyFor > 1.0) DoubleArray(3) { moved[it] - steady[it] * dt } else moved   // without walking round a bend, or drift
        shake.turn(t, dot(own, upAxis)); nod.turn(t, dot(own, nodAxis))
        history.addLast(t to q)
        while (history.size > 2 && t - history.first().first > SPEED_SPAN) history.removeFirst()
        val (t0, q0) = history.first()
        speed = if (t - t0 > 0.05) angle(rel(q0, q)) / (t - t0) else speed
        prevQ = q

        // While the head is being tilted, the upright pose the tilt is measured from must stay
        // put – otherwise it creeps towards the tilt. But only briefly: an offset that just sits
        // there for seconds is the resting pose being wrong, and it must catch up (10 Dec: stuck
        // at 0.45 for over a minute after a reconnect).
        if (abs(tiltAngle) > tiltThreshold * 0.4) { if (partTiltSince.isNaN()) partTiltSince = t } else partTiltSince = Double.NaN
        val holdingTilt = !partTiltSince.isNaN() && t - partTiltSince < 4.0
        holdingTiltNow = holdingTilt; lastDt = dt
        // a steady turn (walking) isn't "moving" here: the pose catches up with it as when still
        if (speed - sqrt(dot(steady, steady)) < 0.35) {
            fastBase = toward(fastBase!!, q, min(1.0, dt / 0.8))
            // just after the sensor restarted, a slow change is the sensor settling, not you
            val settling = t < freshUntil && speed < 0.25
            slowBase = toward(slowBase!!, q, min(1.0, dt / (if (settling) 0.3 else if (holdingTilt) 60.0 else 8.0)))
        } else {
            // Keep following slowly even while moving, so a slow drift or a change of posture
            // can never freeze the resting pose for good. Gestures last well under a second,
            // so this hardly changes them.
            fastBase = toward(fastBase!!, q, min(1.0, dt / 4.0))
            slowBase = toward(slowBase!!, q, min(1.0, dt / (if (holdingTilt) 60.0 else 20.0)))
        }

        // move the resting pose along with any steady turn (walking), so only the quick
        // back-and-forth of a nod or shake is left
        if (steady[0] != 0.0 || steady[1] != 0.0 || steady[2] != 0.0)
            fastBase = normQ(mul(fastBase!!, expQ(DoubleArray(3) { steady[it] * dt })))
        updateAxes(slowBase!!)
        // turn left, nod down and tilt left always sit the same way round; if these don't, one of
        // them was recorded backwards and "down" can't be trusted
        nod.bothWays = defaultsDontFit || dot(cross(upAxis, nodAxis), tiltAxis) > 0
        val r = rotVec(rel(fastBase!!, q))
        nod.update(t, dot(r, nodAxis), window)
        shake.update(t, dot(r, upAxis), window)
        // (a shake that counted doesn't: nodding straight after pausing by mistake must work)
        if (abs(shake.dev) > BIG_TURN && !(lastGesture == Gesture.SHAKE && t < sameUntil)) lastBigTurn = t
        if (mode != Mode.IN_CALL) { nodWatch.watch(t); shakeWatch.watch(t) }
        tiltAngle = dot(rotVec(rel(slowBase!!, q)), tiltAxis)
        tiltNow = dot(r, tiltAxis)
        absTilt = absoluteTilt(q)

        // A shake can't be a spinning sensor (that keeps going one way), so it comes before the spin
        // check, which took hard shaking for the start of a spin.
        if (mode != Mode.IN_CALL) {
            val swings = shake.rhythm(t)
            val again = lastGesture == Gesture.SHAKE && t < sameUntil
            // still shaking after it counted: that's the same shake
            if (again && swings >= 2) sameUntil = maxOf(sameUntil, t + 0.8)
            if (swings >= shakeSwings + (if (mode == Mode.DOUBLE) 2 else 0) && !again && t >= blockedUntil &&
                shake.range(t, 1.2) > nod.range(t, 1.2)) return fire(t, Gesture.SHAKE)
        }

        // A drift that's building up but not confirmed yet: don't trust anything either
        if (spinStarting) driftBlockedUntil = maxOf(driftBlockedUntil, t + 0.5)
        if (t < driftBlockedUntil && steadyRate < STEADY_MIN) { why("the head was turning one way (spin check)"); return null }
        // The pause after a nod or shake stops its own bounce-back counting as another one.
        if (t < blockedUntil) { why("just after another gesture"); return null }

        return when (mode) {
            Mode.IN_CALL -> null
            Mode.SINGLE, Mode.DOUBLE -> {
                val single = mode == Mode.SINGLE
                // A tilt must never count as a nod: skip while the head is *being* tilted (more
                // tilt than nod right now). A tilted posture you've been in for a while doesn't
                // block nods any more – that was stopping most nods.
                val tilted = abs(tiltNow) > tiltThreshold * 0.8 && abs(tiltNow) > abs(nod.dev)
                // Looking about, talking or walking dips the head too, so a nod has to start from a calm one.
                val count = nodCount ?: if (single) 1 else 2
                val nodReady = !(lastGesture == Gesture.NOD && t < sameUntil) && !tilted && count != 0 &&
                    (nod.nods(t, count) ?: if (nodCount == null && single) nod.slowPair(t) else null)?.let { (start, depth) ->
                        val span = if (nodCount == null) CALM_CALL else CALM_SECONDS
                        val own = countedAt + 0.35     // a gesture that just counted isn't moving about: nod straight after a shake
                        // walking round a bend adds a wobble of its own
                        val bobbing = (if (steadyFor > 1.0) nod.t * 1.1 else depth * CALM_NOD).coerceIn(0.10, maxOf(0.10, nod.t * 1.1))
                        ((shake.range(start - 0.2, span, own) < CALM_TURN || steadyFor > 2.0) && nod.range(start - 0.2, span, own) < bobbing)
                            .also { if (!it) nodWatch.why("the head was already moving") }
                    } == true
                if (lastGesture == Gesture.NOD && t < sameUntil) nodWatch.why("too soon after the last nod")
                if (lastGesture == Gesture.SHAKE && t < sameUntil) shakeWatch.why("too soon after the last shake")
                if (tilted) nodWatch.why("looked like a head tilt")
                val mostlyNod = nod.range(t, 0.8, countedAt + 0.35) > shake.range(t, 0.8, countedAt + 0.35)
                if (nodReady && !mostlyNod) nodWatch.why("more turning than nodding")
                when {
                    // while turning steadily the leftover turn isn't a shake: a nod only gives way to a real one
                    nodReady && (mostlyNod || steadyFor > 2.0) ->
                        if (justTurned(t)) { nodWatch.why("right after turning your head"); nod.reset(); null } else fire(t, Gesture.NOD)
                    else -> null
                }
            }
        }
    }

    private fun fire(t: Double, g: Gesture): Gesture {
        nod.reset(); shake.reset(); shake.used(t)
        nodWatch.cancel(); shakeWatch.cancel()
        // The full pause only stops the *same* gesture repeating (a shake's bounce-back being
        // read as a second shake). Switching to the other one – pausing by mistake and nodding
        // straight away to play again – only waits for the head to settle.
        blockedUntil = t + SWITCH_PAUSE
        countedAt = t
        lastGesture = g; sameUntil = t + cooldown
        return g
    }
    // ------------------------------------------------------------ near misses (for the log)
    //
    // A nod or shake that wasn't counted leaves no trace in the log, so "nodding does nothing"
    // can't be looked into. Each move past the threshold is watched, and if no gesture
    // follows, the reasons it didn't count are reported once.

    /** A move that looked like a nod or shake but didn't count, with why (read and cleared by the service). */
    var nearMiss: String? = null

    private fun why(r: String) { nodWatch.why(r); shakeWatch.why(r) }

    private inner class Watch(val name: String, val axis: Axis, val turnsBoth: Boolean) {
        private var start = Double.NaN; private var peak = 0.0; private var back = Double.NaN
        private var sawPos = false; private var sawNeg = false
        private val reasons = linkedSetOf<String>()
        fun why(r: String) { if (!start.isNaN()) reasons += r }
        fun cancel() { start = Double.NaN }
        fun watch(t: Double) {
            val d = axis.dev
            if (start.isNaN()) {
                if (abs(d) > axis.t) { start = t; peak = abs(d); back = Double.NaN; reasons.clear(); sawPos = d > 0; sawNeg = d < 0 }
                return
            }
            peak = maxOf(peak, abs(d))
            if (d > axis.t) sawPos = true
            if (d < -axis.t) sawNeg = true
            if (back.isNaN() && abs(d) < axis.t * 0.4) back = t - start
            if (t - start < 1.5) return
            val shape = when {
                turnsBoth -> "not a quick left-right-left-right"
                !turnsBoth && back.isNaN() -> "head didn't come back (still %.2f)".format(abs(d))
                !turnsBoth && back > 0.9 -> "came back too slowly (%.1f s)".format(back)
                else -> null
            }
            val all = listOfNotNull(shape) + reasons
            nearMiss = "$name not counted: ${all.ifEmpty { listOf("no clear reason") }.joinToString(", ")} – moved %.2f (needs %.2f)".format(peak, axis.t)
            start = Double.NaN
        }
    }
    private val nodWatch = Watch("Nod", nod, false)
    private val shakeWatch = Watch("Shake", shake, true)

    private var lastGesture: Gesture? = null
    private var countedAt = Double.NEGATIVE_INFINITY
    private var sameUntil = 0.0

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
        /** How far the head has really turned (added up, no resting pose involved). */
        private val path = ArrayDeque<Pair<Double, Double>>()
        private var total = 0.0
        fun turn(now: Double, by: Double) {
            total += by
            path.addLast(now to total)
            while (now - path.first().first > PATH_SECONDS) path.removeFirst()
        }
        /** The head itself came back up, rather than staying down until the resting pose had followed it. */
        private fun cameBack(from: Double, depth: Double): Boolean {
            val before = path.lastOrNull { it.first <= from - 0.1 }?.second ?: return true
            return (total - before) * dir < depth * 0.75 + 0.05
        }
        /** How much it moved about during the [span] seconds before [until]. */
        fun range(until: Double, span: Double, notBefore: Double = Double.NEGATIVE_INFINITY): Double {
            var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
            for ((at, v) in path) if (at <= until && at >= until - span && at >= notBefore) { lo = minOf(lo, v); hi = maxOf(hi, v) }
            return if (hi < lo) 0.0 else hi - lo
        }
        var dev = 0.0
        /** Count returns from either side (when it isn't sure which way is down). */
        var bothWays = false

        fun update(now: Double, value: Double, window: Double) {
            dev = value
            if (abs(dev) > t * 0.4) dipPeak = maxOf(dipPeak, abs(dev))
            if (dev > t && dir != 1) {
                if (dir == 0) excursionStart = now
                dir = 1
            } else if (dev < -t && dir != -1) {
                if (dir == 0) excursionStart = now
                dir = -1
            } else if (abs(dev) < maxOf(t * 0.4, dipPeak * BACK) && dir != 0) {
                // Only dips downward are nods. After looking down for a moment the resting pose has
                // followed the head, so coming back up looks like a quick swing the other way: on
                // 23 Dec 16 of 29 nods were that (looking down at the phone and up again).
                val took = now - excursionStart
                if ((dir == 1 || bothWays) && took <= 0.9 && cameBack(excursionStart, dipPeak)) dips.addLast(Dip(excursionStart, now, dipPeak))
                while (dips.isNotEmpty() && now - dips.first().end > window) dips.removeFirst()
                if ((dir == 1 || bothWays) && took <= SLOW_NOD && cameBack(excursionStart, dipPeak)) slow.addLast(Dip(excursionStart, now, dipPeak))
                while (slow.isNotEmpty() && now - slow.first().end > SLOW_PAIR) slow.removeFirst()
                dipPeak = 0.0
                dir = 0
            }
        }

        private class Dip(val start: Double, val end: Double, val peak: Double)
        private val dips = ArrayDeque<Dip>()
        private var dipPeak = 0.0
        /** The last [count] nods, done just now: quick, and if two, about as deep as each other and close
         *  together. Returns when the first began and how deep, or null. */
        fun nods(now: Double, count: Int): Pair<Double, Double>? {
            val b = dips.lastOrNull() ?: return null
            if (now - b.end > 0.1) return null
            if (count == 1) return (b.start to b.peak).takeIf { b.end - b.start < ONE_NOD + DEEPER * b.peak }
            val a = dips.getOrNull(dips.size - 2) ?: return null
            return (a.start to minOf(a.peak, b.peak)).takeIf { b.start - a.end < PAIR_GAP && maxOf(a.peak, b.peak) < PAIR_RATIO * minOf(a.peak, b.peak) }
        }
        /** Two unhurried nods in a row, the second one just now. */
        fun slowPair(now: Double): Pair<Double, Double>? {
            if (slow.size < 2 || now - slow.last().end > 0.1) return null
            return slow[slow.size - 2].let { it.start to it.peak }
        }
        private val slow = ArrayDeque<Dip>()

        /**
         * How many swings of a shake have just been made: each back the other way, big enough, and
         * following the one before without a stop. That last part is what sets a shake apart: looking
         * left, right and back again makes the same swings, but the eyes rest on something in between
         * (on 31 Dec three swings of any rhythm paused the music about once a minute).
         */
        private var usedUntil = 0.0
        /** These swings have counted; the next shake needs new ones. */
        fun used(now: Double) { usedUntil = now }
        fun rhythm(now: Double): Int {
            val need = 0.9 * t
            // turning points: (time, value); a swing back has to be [need] big to count
            val turns = ArrayList<Pair<Double, Double>>()
            val fresh = path.firstOrNull { it.first >= usedUntil } ?: return 0
            var dir = 0; var hi = fresh; var lo = fresh
            for (p in path) {
                if (p.first < usedUntil) continue
                if (p.second > hi.second) hi = p
                if (p.second < lo.second) lo = p
                if (dir != 1 && p.second - lo.second > need) { turns += lo; dir = 1; hi = p }
                else if (dir != -1 && hi.second - p.second > need) { turns += hi; dir = -1; lo = p }
            }
            if (dir == 0) return 0
            turns += if (dir == 1) hi else lo
            if (now - turns.last().first > 0.25) return 0
            // when each swing passed its middle
            val mids = ArrayList<Double>(); val sizes = ArrayList<Double>()
            var i = 0
            for (k in 1 until turns.size) {
                val (from, a) = turns[k - 1]; val (to, b) = turns[k]
                while (i < path.size && path[i].first < from) i++
                val half = (a + b) / 2
                while (i < path.size && path[i].first < to && (path[i].second < half) == (a < half)) i++
                mids += path[minOf(i, path.size - 1)].first; sizes += abs(b - a)
            }
            var n = 1
            for (k in mids.size - 1 downTo 1) {
                val gap = mids[k] - mids[k - 1]
                if (gap > SWING_GAP) break
                // even: neither the pace nor the size changes much (the first and last swing are half ones)
                if (k + 1 < mids.size && (mids[k + 1] - mids[k]).let { maxOf(it, gap) > PACE_RATIO * minOf(it, gap) && k + 1 < mids.size - 1 }) break
                if (maxOf(sizes[k], sizes[k - 1]) > SIZE_RATIO * minOf(sizes[k], sizes[k - 1]) && k < mids.size - 1) break
                n++
            }
            return n
        }
        fun reset() { slow.clear(); dips.clear(); dipPeak = 0.0; dir = 0 }
    }
}
