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
 *  SINGLE  (call ringing): one quick nod (down & back) or one quick shake (swing each way)
 *  DOUBLE  (music):        two nods / two shakes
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
        const val SLOW_NOD = 1.6            // s: a nod too slow to count alone (0.9 s) still counts…
        const val SLOW_PAIR = 3.5           // …if you nod again within this long
        const val BIG_TURN = 0.3            // turning the head this far (rad, ~17°) is looking round…
        const val AFTER_TURN = 2.0          // …and nods don't count for this long after
        const val AFTER_TURN_TWICE = 0.6    // …or this long when it takes two nods, which looking round doesn't make
        const val PAIR_GAP = 1.25            // s at most between two nods that belong together
        const val PAIR_RATIO = 2.0          // the deeper one at most this much deeper
        const val STEADY_RATE_SECONDS = 1.5  // steady turning: the average rate over about this long…
        const val STEADY_MIN = 0.2           // …beyond this (rad/s) moves the resting pose along (fully from twice this)
        const val DRIFT_WINDOW = 4.0     // seconds
        const val ZIGZAG_SECONDS = 1.6   // a shake's three swings fit in this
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
        shake.turn(t, dot(moved, upAxis))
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

        // Three swings back and forth can't be a spinning sensor (that keeps going one way), so this
        // comes before the spin check, which took hard shaking for the start of a spin.
        if (mode == Mode.SINGLE && t >= blockedUntil && !(lastGesture == Gesture.SHAKE && t < sameUntil) &&
            shake.zigzag(t) && shake.strength() * shake.t > nod.strength() * nod.t) return fire(t, Gesture.SHAKE)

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
                // Music needs two clear, quick gestures: two nods that each go down and come
                // straight back, or a shake that swings left-right-left (or right-left-right).
                // Slow posture changes, chewing or looking around don't add up to that.
                val nodReady = !(lastGesture == Gesture.NOD && t < sameUntil) && !tilted && nodCount != 0 && (if (nodCount == 2) nod.nodPair(t, lastBigTurn) else if (nodCount?.let { it == 1 } ?: single) nod.quickReturns(t) >= 1 || nod.slowPair(t) else nod.quickReturnsInWindow() >= 2)
                val shakeReady = !(lastGesture == Gesture.SHAKE && t < sameUntil) && if (single) shake.quickBothWays(t, offCentre = steadyFor > 2.0) && shake.passedMiddle() else shake.alternatingSwings() >= 3
                if (lastGesture == Gesture.NOD && t < sameUntil) nodWatch.why("too soon after the last nod")
                if (lastGesture == Gesture.SHAKE && t < sameUntil) shakeWatch.why("too soon after the last shake")
                if (tilted) nodWatch.why("looked like a head tilt")
                if (nodReady && nod.strength() < shake.strength()) nodWatch.why("more turning than nodding")
                if (shakeReady && shake.strength() < nod.strength()) shakeWatch.why("more nodding than turning")
                when {
                    // while turning steadily the leftover turn isn't a shake: a nod only gives way to a real one
                    nodReady && (nod.strength() >= shake.strength() || (steadyFor > 2.0 && !shakeReady)) ->
                        if (justTurned(t)) { nodWatch.why("right after turning your head"); nod.reset(); null } else fire(t, Gesture.NOD)
                    shakeReady && shake.strength() >= nod.strength() -> fire(t, Gesture.SHAKE)
                    else -> null
                }
            }
        }
    }

    private fun fire(t: Double, g: Gesture): Gesture {
        nod.reset(); shake.reset()
        nodWatch.cancel(); shakeWatch.cancel()
        // The full pause only stops the *same* gesture repeating (a shake's bounce-back being
        // read as a second shake). Switching to the other one – pausing by mistake and nodding
        // straight away to play again – only waits for the head to settle.
        blockedUntil = t + SWITCH_PAUSE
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
                turnsBoth && !(sawPos && sawNeg) -> "only turned one way"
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
        private val beats = ArrayDeque<Pair<Double, Int>>()
        private val returns = ArrayDeque<Double>()
        private val slowReturns = ArrayDeque<Double>()
        private val peaks = ArrayDeque<Pair<Double, Double>>()
        private val values = ArrayDeque<Pair<Double, Double>>()
        /** How far the head has really turned (added up, no resting pose involved), for [zigzag]. */
        private val turned = ArrayDeque<Pair<Double, Double>>()
        private var total = 0.0
        fun turn(now: Double, by: Double) {
            total += by
            turned.addLast(now to total)
            while (now - turned.first().first > ZIGZAG_SECONDS) turned.removeFirst()
        }
        var dev = 0.0
        /** Count returns from either side (when it isn't sure which way is down). */
        var bothWays = false

        fun update(now: Double, value: Double, window: Double) {
            dev = value
            if (abs(dev) > t * 0.4) dipPeak = maxOf(dipPeak, abs(dev))
            if (dev > t && dir != 1) {
                if (dir == 0) excursionStart = now
                dir = 1; beats.addLast(now to 1)
            } else if (dev < -t && dir != -1) {
                if (dir == 0) excursionStart = now
                dir = -1; beats.addLast(now to -1)
            } else if (abs(dev) < t * 0.4 && dir != 0) {
                // Only dips downward are nods. After looking down for a moment the resting pose has
                // followed the head, so coming back up looks like a quick swing the other way: on
                // 23 Dec 16 of 29 nods were that (looking down at the phone and up again).
                val took = now - excursionStart
                if ((dir == 1 || bothWays) && took <= 0.9) { returns.addLast(now); dips.addLast(Dip(excursionStart, now, dipPeak)) }
                while (dips.isNotEmpty() && now - dips.first().end > window) dips.removeFirst()
                dipPeak = 0.0
                if ((dir == 1 || bothWays) && took <= SLOW_NOD) slowReturns.addLast(now)
                dir = 0
            }
            peaks.addLast(now to abs(dev) / t)
            values.addLast(now to dev)
            while (values.isNotEmpty() && now - values.first().first > 1.0) values.removeFirst()
            while (beats.isNotEmpty() && now - beats.first().first > window) beats.removeFirst()
            while (returns.isNotEmpty() && now - returns.first() > window) returns.removeFirst()
            while (slowReturns.isNotEmpty() && now - slowReturns.first() > SLOW_PAIR) slowReturns.removeFirst()
            while (peaks.isNotEmpty() && now - peaks.first().first > window) peaks.removeFirst()
        }

        fun quickReturnsInWindow() = returns.size

        private class Dip(val start: Double, val end: Double, val peak: Double)
        private val dips = ArrayDeque<Dip>()
        private var dipPeak = 0.0
        /** Two nods on purpose: about as deep as each other, close together, the second just now,
         *  and facing the same way throughout. Dips while looking about are uneven and scattered. */
        fun nodPair(now: Double, lastTurn: Double): Boolean {
            if (dips.size < 2) return false
            val b = dips[dips.size - 1]; val a = dips[dips.size - 2]
            return now - b.end < 0.3 && b.start - a.end < PAIR_GAP && maxOf(a.peak, b.peak) < PAIR_RATIO * minOf(a.peak, b.peak) &&
                lastTurn < a.start
        }
        /** Two unhurried nods in a row, the second one just now. */
        fun slowPair(now: Double) = slowReturns.size >= 2 && now - slowReturns.last() <= 0.5
        /** Longest run of swings that each go the opposite way to the one before. */
        fun alternatingSwings(): Int {
            var best = 0; var run = 0; var last = 0
            for ((_, d) in beats) { run = if (d == -last) run + 1 else 1; last = d; best = maxOf(best, run) }
            return best
        }
        /** Three quick swings in a row, each back the other way (left-right-left), wherever the
         *  middle is. If you're facing a little to one side when you shake, every swing can land on
         *  the same side of the resting pose: on 31 Dec over a minute of shakes was turned down as
         *  "only turned one way". Looking aside and back is only two swings. */
        fun zigzag(now: Double): Boolean = swings().let { it.first.size >= 3 && now - it.second < 0.3 }

        /** Looking hard to one side and back can seem to pass the middle, because the resting pose
         *  has followed the head. Really passing it takes a swing back that's bigger than the one out. */
        fun passedMiddle(): Boolean = swings().first.let { l -> l.size > 2 || l.size == 2 && l[1] > l[0] + 0.4 * t }

        /** The size of each swing in the last moments, and when the latest one got furthest. */
        private fun swings(): Pair<List<Double>, Double> {
            val size = 0.9 * t
            val legs = mutableListOf<Double>()
            var dir = 0; var end = 0.0; var endAt = 0.0   // jitter at the turning point doesn't move the end
            var hi = Double.NaN; var lo = Double.NaN     // extremes since the last change of direction
            for ((at, v) in turned) {
                if (hi.isNaN()) { hi = v; lo = v; continue }
                when {
                    dir != 1 && v - lo > size -> { dir = 1; legs += v - lo; hi = v; end = at; endAt = v }
                    dir != -1 && hi - v > size -> { dir = -1; legs += hi - v; lo = v; end = at; endAt = v }
                    dir == 1 && v > hi -> { legs[legs.size - 1] += v - hi; hi = v; if (v - endAt > 0.15 * size) { end = at; endAt = v } }
                    dir == -1 && v < lo -> { legs[legs.size - 1] += lo - v; lo = v; if (endAt - v > 0.15 * size) { end = at; endAt = v } }
                    dir == 0 -> { hi = maxOf(hi, v); lo = minOf(lo, v) }
                }
            }
            return legs to end
        }
        fun quickReturns(now: Double) = returns.count { now - it <= 0.5 }
        fun quickBothWays(now: Double, offCentre: Boolean = false): Boolean {
            val recent = beats.filter { now - it.first <= 1.0 }
            return (recent.any { it.second > 0 } && recent.any { it.second < 0 }) || (offCentre && bigSwing())
        }
        /** Left and right within the last second, when the head isn't back in the middle (while
         *  walking the resting pose lags a little): a swing of more than twice the threshold
         *  that goes at least half the threshold past the middle on the other side, and comes
         *  back – looking to one side and back doesn't go past the middle. */
        private fun bigSwing(): Boolean {
            if (values.size < 3) return false
            val hi = values.maxByOrNull { it.second }!!; val lo = values.minByOrNull { it.second }!!
            if (hi.second - lo.second < 2.2 * t || hi.second < 0.5 * t && lo.second > -0.5 * t) return false
            if (hi.second > 0.5 * t && lo.second < -0.5 * t) {
                // came back from the later extreme by at least the threshold
                val last = if (hi.first > lo.first) hi else lo
                return abs(dev - last.second) > t
            }
            return false
        }
        fun strength() = peaks.maxOfOrNull { it.second } ?: 0.0
        fun reset() { beats.clear(); returns.clear(); slowReturns.clear(); dips.clear(); dipPeak = 0.0; peaks.clear(); values.clear(); turned.clear(); dir = 0 }
    }
}
