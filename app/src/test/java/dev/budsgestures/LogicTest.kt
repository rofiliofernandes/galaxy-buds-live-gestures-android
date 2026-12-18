package dev.budsgestures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

class LogicTest {

    // ------------------------------------------------------------ protocol

    private val realBody = intArrayOf(0x61, 0x02, 0x00, 0x4B, 0x5F, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x05, 0x00, 0x02, 0x00, 0x13, 0x0F, 0xF3).map { it.toByte() }.toByteArray()

    @Test fun crcMatchesRealPacket() {
        assertEquals(0xF30F, BudsProtocol.crc16(realBody.copyOfRange(0, realBody.size - 2)))
    }

    @Test fun encodeReproducesRealFrame() {
        val frame = byteArrayOf(0xFD.toByte(), realBody.size.toByte(), 0) + realBody + byteArrayOf(0xDD.toByte())
        assertTrue(BudsProtocol.encode(0x61, realBody.copyOfRange(1, realBody.size - 2)).contentEquals(frame))
    }

    @Test fun decoderHandlesNoiseAndSplitChunks() {
        val frame = BudsProtocol.encode(0x61, realBody.copyOfRange(1, realBody.size - 2))
        val keepAlive = BudsProtocol.encode(BudsProtocol.SPATIAL_AUDIO_CONTROL, 4)
        val stream = byteArrayOf(1, 2, 0xFD.toByte(), 9) + frame + keepAlive
        val d = BudsProtocol.Decoder()
        val all = d.feed(stream.copyOfRange(0, 10)) + d.feed(stream.copyOfRange(10, stream.size))
        assertEquals(listOf(0x61, 195), all.map { it.id })
    }

    @Test fun decoderRejectsCorruptFrame() {
        val frame = BudsProtocol.encode(0x61, realBody.copyOfRange(1, realBody.size - 2))
        frame[6] = 0x77
        assertTrue(BudsProtocol.Decoder().feed(frame).isEmpty())
    }

    @Test fun grvMatchesAppScreenshot() {
        // Values from the Galaxy Buds Client "Spatial sensor test" screenshot
        val q = floatArrayOf(0.7647f, -0.6279f, -0.1319f, 0.0035f)
        val p = ByteArray(10); p[0] = 32
        for (i in 0..3) {
            val s = Math.round(q[i] * 10000).toShort().toInt()
            p[1 + i * 2] = s.toByte(); p[2 + i * 2] = (s shr 8).toByte()
        }
        val (roll, pitch) = BudsProtocol.rollPitch(assertNotNullAndGet(BudsProtocol.parseGrv(p)))
        assertTrue(abs(roll - 2.964972) < 0.003)
        assertTrue(abs(pitch - 0.19863622) < 0.003)
    }

    private fun <T> assertNotNullAndGet(v: T?): T { assertNotNull(v); return v!! }

    // ------------------------------------------------------------ gestures (3D head axes)

    private val rng = java.util.Random(1)
    private val base = doubleArrayOf(0.0035, 0.7647, -0.6279, -0.1319)   // w,x,y,z from the user's screenshot

    private fun mulQ(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[0]*b[0]-a[1]*b[1]-a[2]*b[2]-a[3]*b[3], a[0]*b[1]+a[1]*b[0]+a[2]*b[3]-a[3]*b[2],
        a[0]*b[2]-a[1]*b[3]+a[2]*b[0]+a[3]*b[1], a[0]*b[3]+a[1]*b[2]-a[2]*b[1]+a[3]*b[0])

    /** Head pose = base rotated (in the earbud frame) by turn/nod/tilt angles in radians. */
    private fun pose(turn: Double, nod: Double, tilt: Double): DoubleArray {
        val v = DoubleArray(3) { GestureDetector.TURN_LEFT[it] * turn + GestureDetector.NOD_DOWN[it] * nod + GestureDetector.TILT_LEFT[it] * tilt }
        val a = sqrt(v[0]*v[0] + v[1]*v[1] + v[2]*v[2])
        val d = if (a < 1e-12) doubleArrayOf(1.0, 0.0, 0.0, 0.0)
                else doubleArrayOf(cos(a/2), v[0]/a*sin(a/2), v[1]/a*sin(a/2), v[2]/a*sin(a/2))
        val n = doubleArrayOf(1.0, rng.nextGaussian()*0.003, rng.nextGaussian()*0.003, rng.nextGaussian()*0.003)
        return mulQ(mulQ(base, d), n)
    }

    private fun run(dur: Double, mode: GestureDetector.Mode,
                    turn: (Double) -> Double = { 0.0 }, nod: (Double) -> Double = { 0.0 }, tilt: (Double) -> Double = { 0.0 }
    ): List<GestureDetector.Gesture> {
        val det = GestureDetector(); val out = mutableListOf<GestureDetector.Gesture>()
        det.setUpright(GestureDetector.upOf(base))
        var i = 0
        while (i / 20.0 < dur) {
            val t = i / 20.0
            val q = pose(turn(t), nod(t), tilt(t))
            det.feed(t, q[1], q[2], q[3], q[0], mode)?.let { out += it }
            i++
        }
        return out
    }

    private fun osc(t0: Double, n: Int, a: Double, per: Double) =
        { t: Double -> if (t in t0..t0 + n * per) a * sin(2 * PI * (t - t0) / per) else 0.0 }
    private fun dip(t0: Double, n: Int, a: Double, per: Double) =
        { t: Double -> if (t in t0..t0 + n * per) a * sin(PI * (t - t0) / per).pow(2) else 0.0 }
    private fun ramp(t: Double, t0: Double, d: Double, a: Double, b: Double) =
        if (t < t0) a else if (t > t0 + d) b else a + (b - a) * (1 - cos(PI * (t - t0) / d)) / 2
    private fun hold(t: Double, t0: Double, t1: Double, a: Double) =   // move to a, hold, move back
        if (t < t1) ramp(t, t0, 0.3, 0.0, a) else ramp(t, t1, 0.3, a, 0.0)

    private val D = GestureDetector.Mode.DOUBLE
    private val S = GestureDetector.Mode.SINGLE
    private val C = GestureDetector.Mode.IN_CALL
    private val NOD = GestureDetector.Gesture.NOD
    private val SHAKE = GestureDetector.Gesture.SHAKE
    private val TICK = GestureDetector.Gesture.TILT_TICK
    private val HANGUP = GestureDetector.Gesture.TILT_HANGUP
    private val CANCEL = GestureDetector.Gesture.TILT_CANCEL

    @Test fun stillDoesNothing() { for (m in listOf(D, S, C)) assertEquals(emptyList<Any>(), run(10.0, m)) }
    @Test fun doubleShake() = assertEquals(listOf(SHAKE), run(8.0, D, turn = osc(3.0, 2, 0.8, 0.6)))
    @Test fun doubleNod() = assertEquals(listOf(NOD), run(8.0, D, nod = dip(3.0, 2, 0.35, 0.5)))
    @Test fun singleNodIgnoredForMusic() = assertEquals(emptyList<Any>(), run(8.0, D, nod = dip(3.0, 1, 0.35, 0.5)))
    @Test fun lookingDownTwiceSlowlyIsNotADoubleNod() = assertEquals(emptyList<Any>(),
        run(10.0, D, nod = { t -> hold(t, 3.0, 4.2, 0.4) + hold(t, 5.0, 6.2, 0.4) }))
    @Test fun lookingLeftThenBackIsNotADoubleShake() = assertEquals(emptyList<Any>(),
        run(10.0, D, turn = { t -> hold(t, 3.0, 3.8, 0.8) }))
    @Test fun lookingAsideIgnored() = assertEquals(emptyList<Any>(), run(10.0, D, turn = { hold(it, 3.0, 6.0, 1.0) }))

    @Test fun singleNodAnswers() = assertEquals(listOf(NOD), run(8.0, S, nod = dip(3.0, 1, 0.35, 0.5)))
    @Test fun singleShakeDeclines() = assertEquals(listOf(SHAKE), run(8.0, S, turn = osc(3.0, 1, 0.6, 0.7)))
    @Test fun lookingDownAtPhoneDoesNotAnswer() = assertEquals(emptyList<Any>(), run(10.0, S, nod = { hold(it, 3.0, 5.0, 0.6) }))
    @Test fun crossingStreetDoesNotDecline() = assertEquals(emptyList<Any>(), run(10.0, S, turn = { t ->
        when { t < 4.4 -> ramp(t, 3.0, 0.4, 0.0, 1.0); t < 5.8 -> ramp(t, 4.4, 0.5, 1.0, -1.0)
               t < 7.2 -> ramp(t, 5.8, 0.5, -1.0, 1.0); else -> ramp(t, 7.2, 0.4, 1.0, 0.0) } }))

    // The bug the new axes fix: tilting the head side to side must not count as nodding.
    @Test fun tiltingSideToSideIsNotANod() {
        assertEquals(emptyList<Any>(), run(10.0, D, tilt = osc(3.0, 3, 0.45, 1.2)))
        assertEquals(emptyList<Any>(), run(10.0, S, tilt = { hold(it, 3.0, 4.5, 0.5) }))
    }

    @Test fun tiltLeftHeld3sHangsUpWithBeeps() = assertEquals(listOf(TICK, TICK, HANGUP),
        run(10.0, C, tilt = { hold(it, 3.0, 7.0, 0.5) }))

    @Test fun tiltHeld5sHangsUpAfterFiveBeeps() {
        val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base)); det.setHangUpSeconds(5)
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 20.0 < 12.0) {
            val t = i / 20.0; val q = pose(0.0, 0.0, hold(t, 3.0, 9.0, 0.5))
            det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }
            i++
        }
        assertEquals(listOf(TICK, TICK, TICK, TICK, HANGUP), out)
    }

    // 10 Dec: the buds reconnected mid-call; the restarted sensor's "straight" was ~0.45 off,
    // the app kept measuring from the old pose for over a minute, and a straight head with
    // ordinary small movements hung the call up.
    @Test fun reconnectedSensorDoesNotHangUp() {
        val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base))
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 20.0 < 90.0) {
            val t = i / 20.0
            i++
            if (t > 5.0 && t < 15.0) continue                  // disconnected for 10 s
            // the restarted sensor's "straight" settling 0.45 off over 2.5 s
            val shift = if (t >= 15.0) 0.45 * minOf(1.0, (t - 15.0) / 2.5) else 0.0
            val wobble = 0.07 * sin(2 * PI * 0.15 * t) + 0.03 * sin(2 * PI * 0.7 * t)
            val q = pose(0.05 * sin(2 * PI * 0.2 * t), 0.03 * sin(2 * PI * 0.3 * t), shift + wobble)
            det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }
        }
        assertTrue("straight head after a reconnect: $out", HANGUP !in out && TICK !in out)
    }

    // Practice and every call switch the sensor on; a tilt made in the first seconds must
    // count (the first fix for the reconnect ignored everything for 4 s).
    @Test fun tiltRightAfterSensorStartsHangsUp() {
        for (start in listOf(1.0, 2.0, 3.0, 5.0)) {
            val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base))
            val out = mutableListOf<GestureDetector.Gesture>()
            var i = 0
            while (i / 20.0 < 30.0) {
                val t = i / 20.0
                i++
                if (t > 5.0 && t < 15.0) continue
                val q = pose(0.0, 0.0, hold(t, 15.0 + start, 15.0 + start + 5.0, 0.55))
                det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }
            }
            assertTrue("tilt ${start}s after the sensor started: $out", out == listOf(TICK, TICK, HANGUP))
        }
    }

    // A quick lean to the right during the countdown cancels it, even a small one that leaves
    // the head still tilted left, and straightening up afterwards doesn't start another.
    @Test fun leaningRightCancelsTheCountdown() {
        val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base)); det.setHangUpSeconds(3)
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 20.0 < 20.0) {
            val t = i / 20.0; i++
            // tilt left 0.5 at 3 s; at 4.6 s lean right to 0.25 in 0.2 s; at 6 s back upright
            val tilt = when {
                t < 3.0 -> 0.0
                t < 3.3 -> 0.5 * (t - 3.0) / 0.3
                t < 4.6 -> 0.5
                t < 4.8 -> 0.5 - 0.25 * (t - 4.6) / 0.2
                t < 6.0 -> 0.25
                t < 6.5 -> 0.25 * (1 - (t - 6.0) / 0.5)
                else -> 0.0
            }
            val q = pose(0.0, 0.0, tilt)
            det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }
        }
        assertTrue("lean right: $out", out == listOf(TICK, CANCEL))
    }

    private fun runLookUp(dur: Double, nod: (Double) -> Double, turn: (Double) -> Double = { 0.0 }): List<GestureDetector.Gesture> {
        val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base)); det.lookUpEnabled = true
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 20.0 < dur) {
            val t = i / 20.0; i++
            val q = pose(turn(t), nod(t), 0.0)
            det.feed(t, q[1], q[2], q[3], q[0], S)?.let { out += it }
        }
        return out
    }

    @Test fun lookUpAndHoldStartsAssistant() {
        val out = runLookUp(10.0, { t -> hold(t, 3.0, 5.0, -0.5) })     // chin up 0.5 for 2 s
        assertTrue("look up: $out", out == listOf(GestureDetector.Gesture.LOOK_UP))
    }

    @Test fun lookingUpBrieflyIsNotAssistant() {
        val out = runLookUp(10.0, { t -> hold(t, 3.0, 3.6, -0.5) })     // glance up for 0.6 s
        assertTrue("glance up: $out", GestureDetector.Gesture.LOOK_UP !in out)
    }

    @Test fun leaningBackSlowlyIsNotAssistant() {
        // easing the head back over 4 s (into a chair) isn't a deliberate look up
        val out = runLookUp(15.0, { t -> -0.6 * ((t - 3.0) / 4.0).coerceIn(0.0, 1.0) })
        assertTrue("lean back: $out", GestureDetector.Gesture.LOOK_UP !in out)
    }

    @Test fun nodsStillWorkWithLookUpOn() {
        val nod = dip(4.0, 1, 0.30, 0.55)
        val out = runLookUp(10.0, nod)
        assertTrue("nod: $out", out == listOf(NOD))
    }

    @Test fun walkingIsNotAssistant() {
        val out = runLookUp(60.0, ::walkNod, ::walkTurn)
        assertTrue("walking: $out", GestureDetector.Gesture.LOOK_UP !in out)
    }

    // S23, 15 Dec: tilting to 0.43 and settling to 0.33 straight away cancelled the countdown.
    @Test fun settlingIntoATiltDoesNotCancel() {
        val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base)); det.setHangUpSeconds(3)
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 20.0 < 12.0) {
            val t = i / 20.0; i++
            val tilt = when {
                t < 3.0 -> 0.0
                t < 3.25 -> 0.45 * (t - 3.0) / 0.25        // quick tilt, overshooting
                t < 3.6 -> 0.45 - 0.12 * (t - 3.25) / 0.35  // settles back to 0.33
                t < 8.0 -> 0.33 + 0.02 * sin(2 * PI * 1.3 * t)
                else -> 0.0
            }
            val q = pose(0.0, 0.0, tilt)
            det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }
        }
        assertTrue("overshoot then hold: $out", out == listOf(TICK, TICK, HANGUP))
    }

    @Test fun realTiltAfterReconnectStillHangsUp() {
        val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base))
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 20.0 < 40.0) {
            val t = i / 20.0
            i++
            if (t > 5.0 && t < 15.0) continue
            val shift = if (t >= 15.0) 0.45 else 0.0
            val q = pose(0.0, 0.0, shift + hold(t, 30.0, 35.0, 0.5))
            det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }
        }
        assertEquals(listOf(TICK, TICK, HANGUP), out)
    }

    @Test fun holdingLongerStillHangsUpOnlyOnce() = assertEquals(listOf(TICK, TICK, HANGUP),
        run(14.0, C, tilt = { hold(it, 3.0, 11.0, 0.5) }))

    @Test fun straighteningUpEarlyCancels() = assertEquals(listOf(TICK, TICK, CANCEL),
        run(10.0, C, tilt = { hold(it, 3.0, 5.6, 0.5) }))

    @Test fun rollingOntoLeftSideInBedDoesNothing() = assertEquals(emptyList<Any>(),
        run(12.0, C, tilt = { hold(it, 3.0, 9.0, 1.57) }))   // ~90° roll, held

    @Test fun rollingOverMidTiltCancels() = assertEquals(listOf(TICK, CANCEL),
        run(12.0, C, tilt = { t -> if (t < 4.5) hold(t, 3.0, 9.0, 0.5) else ramp(t, 4.5, 0.4, 0.5, 1.57) }))

    @Test fun rollingOntoLeftSideInBedDoesNotHangUp() = assertEquals(emptyList<Any>(),
        run(12.0, C, tilt = { hold(it, 3.0, 11.0, 1.5) }))          // ~86°, held

    @Test fun slowRollOntoSideDoesNotHangUp() {
        // passes through the tilt range for ~1 s on the way over
        val g = run(12.0, C, tilt = { t -> ramp(t, 3.0, 1.6, 0.0, 1.5) })
        assertTrue("no hang-up while rolling over: $g", HANGUP !in g)
    }

    @Test fun tiltRightDoesNothing() = assertEquals(emptyList<Any>(),
        run(10.0, C, tilt = { hold(it, 3.0, 7.0, -0.5) }))

    @Test fun briefListeningTiltDoesNothing() = assertEquals(emptyList<Any>(),
        run(10.0, C, tilt = { hold(it, 3.0, 3.7, 0.5) }))

    @Test fun nodsAndShakesWhileTalkingDoNothing() = assertEquals(emptyList<Any>(),
        run(10.0, C, nod = dip(2.0, 2, 0.35, 0.5), turn = osc(5.0, 2, 0.8, 0.6)))

    @Test fun slowDriftIntoTiltDoesNothing() = assertEquals(emptyList<Any>(),
        run(14.0, C, tilt = { t -> ramp(t, 2.0, 6.0, 0.0, 0.5) }))

    // The real screenshots, projected onto the head axes
    private fun angles(b: DoubleArray, q: DoubleArray): Triple<Double, Double, Double> {
        val det = GestureDetector()
        det.feed(0.0, b[1], b[2], b[3], b[0])
        // jump straight to q while "still" (dt = 0 keeps the baseline where it was)
        det.feed(0.0, q[1], q[2], q[3], q[0])
        return Triple(det.shakeDeviation, det.nodDeviation, det.tiltAngle)
    }

    @Test fun realScreenshotsSeparateCleanly() {
        val b1 = doubleArrayOf(0.0035, 0.7647, -0.6279, -0.1319)
        val b2 = doubleArrayOf(0.0125, 0.6585, -0.7304, -0.1718)
        val (turnL, nodL, tiltL0) = angles(b1, doubleArrayOf(0.5469, 0.5712, -0.3859, -0.4714))   // turn left
        val (_, nodD, tiltD) = angles(b1, doubleArrayOf(0.2112, 0.8396, -0.4946, 0.0472))        // nod down
        val (_, nodTL, tiltL) = angles(b2, doubleArrayOf(0.2146, 0.5142, -0.8254, -0.0691))      // tilt left
        val (_, _, tiltR) = angles(b2, doubleArrayOf(-0.1341, 0.7757, -0.5841, -0.1898))         // tilt right
        assertTrue("turn left measured as turn", turnL > 1.2 && abs(nodL) < 0.2 && abs(tiltL0) < 0.2)
        assertTrue("nod down measured as nod", nodD > 0.5 && abs(tiltD) < 0.15)
        assertTrue("tilt left measured as tilt, not nod", tiltL > 0.45 && abs(nodTL) < 0.15)
        assertTrue("tilt right is negative tilt", tiltR < -0.35)
    }

    // ------------------------------------------------------------ another earbud / calibration

    // An earbud sitting at a completely different angle (e.g. the other pair, or the right bud
    // sending the data). Head movements are made in the world: turn about up (world Y),
    // nod about world X, tilt about world Z.
    private fun axisAngle(ax: DoubleArray, a: Double): DoubleArray {
        val n = sqrt(ax[0]*ax[0] + ax[1]*ax[1] + ax[2]*ax[2])
        return doubleArrayOf(cos(a/2), ax[0]/n*sin(a/2), ax[1]/n*sin(a/2), ax[2]/n*sin(a/2))
    }
    private val otherBase = axisAngle(doubleArrayOf(0.3, 0.8, 0.2), 2.0)
    private fun worldPose(turn: Double, nod: Double, tilt: Double): DoubleArray {
        val r = mulQ(mulQ(axisAngle(doubleArrayOf(0.0, 1.0, 0.0), turn), axisAngle(doubleArrayOf(1.0, 0.0, 0.0), nod)),
                     axisAngle(doubleArrayOf(0.0, 0.0, 1.0), tilt))
        val n = doubleArrayOf(1.0, rng.nextGaussian()*0.003, rng.nextGaussian()*0.003, rng.nextGaussian()*0.003)
        return mulQ(mulQ(r, otherBase), n)
    }
    private fun runOther(det: GestureDetector, dur: Double, mode: GestureDetector.Mode,
                         turn: (Double) -> Double = { 0.0 }, nod: (Double) -> Double = { 0.0 }, tilt: (Double) -> Double = { 0.0 }
    ): List<GestureDetector.Gesture> {
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 20.0 < dur) {
            val t = i / 20.0
            val q = worldPose(turn(t), nod(t), tilt(t))
            det.feed(t, q[1], q[2], q[3], q[0], mode)?.let { out += it }
            i++
        }
        return out
    }

    @Test fun otherEarbudShakesWorkWithoutCalibration() {
        val det = GestureDetector()
        assertEquals(listOf(SHAKE), runOther(det, 8.0, S, turn = osc(3.0, 1, 0.6, 0.7)))
        assertTrue("noticed the default axes don't fit", det.defaultsDontFit)
        assertEquals(listOf(SHAKE), runOther(GestureDetector(), 8.0, D, turn = osc(3.0, 2, 0.8, 0.6)))
        assertEquals(emptyList<Any>(), runOther(GestureDetector(), 10.0, D))
    }

    @Test fun calibrationLearnsAnyEarbud() {
        val det = GestureDetector()
        val b = worldPose(0.0, 0.0, 0.0)
        fun rec(turn: (Double) -> Double = { 0.0 }, nod: (Double) -> Double = { 0.0 }, tilt: (Double) -> Double = { 0.0 }) =
            (0 until 100).map { val t = it / 20.0; det.rotationBetween(b, worldPose(turn(t), nod(t), tilt(t))) }
        val axes = GestureDetector.calibrate(
            turns = rec(turn = osc(0.5, 2, 0.7, 1.5)),
            nods = rec(nod = dip(0.5, 2, 0.4, 1.5)),
            tilt = rec(tilt = { hold(it, 0.5, 4.5, 0.45) }))
        assertNotNull(axes)
        val cal = GestureDetector().apply { setHeadAxes(axes) }
        assertEquals(listOf(NOD), runOther(cal, 8.0, S, nod = dip(3.0, 1, 0.35, 0.5)))
        val cal2 = GestureDetector().apply { setHeadAxes(axes) }
        assertEquals(listOf(TICK, TICK, HANGUP), runOther(cal2, 10.0, C, tilt = { hold(it, 3.0, 7.0, 0.5) }))
        val cal3 = GestureDetector().apply { setHeadAxes(axes) }
        assertEquals(emptyList<Any>(), runOther(cal3, 10.0, C, tilt = { hold(it, 3.0, 7.0, -0.5) }))
        val cal4 = GestureDetector().apply { setHeadAxes(axes) }
        assertEquals(emptyList<Any>(), runOther(cal4, 10.0, S, tilt = { hold(it, 3.0, 4.5, 0.5) }))
    }

    @Test fun calibrationRejectsNoMovement() =
        assertEquals(null, GestureDetector.calibrate(List(50) { doubleArrayOf(0.0, 0.0, 0.0) }, List(50) { doubleArrayOf(0.0, 0.0, 0.0) }, List(50) { doubleArrayOf(0.0, 0.0, 0.0) }))

    // ------------------------------------------------------------ calls

    @Test fun callButtonLabels() {
        assertEquals(CallButton.ANSWER, classifyCallButton("Answer"))
        assertEquals(CallButton.DECLINE, classifyCallButton("Decline"))
        assertEquals(CallButton.HANG_UP, classifyCallButton("Hang up"))
        assertEquals(CallButton.HANG_UP, classifyCallButton("End call"))
        assertEquals(CallButton.OTHER, classifyCallButton("Mute"))
        assertEquals(CallButton.OTHER, classifyCallButton("Speaker"))
    }

    @Test fun phoneAppsRecognised() {
        assertTrue(isPhoneApp("com.samsung.android.incallui"))
        assertTrue(isPhoneApp("com.google.android.dialer"))
        assertTrue(!isPhoneApp("com.whatsapp"))
    }

    @Test fun doubleTapAsNextKey() = assertTrue(DoubleTapDetector().onKey(1.0, DoubleTapDetector.KEYCODE_MEDIA_NEXT))

    @Test fun doubleTapAsTwoPlayPause() {
        val d = DoubleTapDetector()
        assertTrue(!d.onKey(1.0, DoubleTapDetector.KEYCODE_MEDIA_PLAY_PAUSE))
        assertTrue(d.onKey(1.4, DoubleTapDetector.KEYCODE_MEDIA_PLAY_PAUSE))
    }

    @Test fun twoSlowTapsAreNotDoubleTap() {
        val d = DoubleTapDetector()
        assertTrue(!d.onKey(1.0, DoubleTapDetector.KEYCODE_MEDIA_PLAY_PAUSE))
        assertTrue(!d.onKey(2.5, DoubleTapDetector.KEYCODE_MEDIA_PLAY_PAUSE))
    }

    // ------------------------------------------------------------ Buds Live status decoding

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun extendedStatusBudsLiveLayout() {
        // 25-byte Buds Live status (revision 9), built from Galaxy Buds Client's byte layout
        val p = bytes(9, 0, 97, 94, 1, 0, 0x12, 101, 0, 1, 0, 0x56, 1, 0, 0, 0, 0, 0, 0, 0, 3, 1, 16, 0, 1)
        val e = BudsProtocol.parseExtendedStatus(p)!!
        assertEquals(97, e.status.batteryL); assertEquals(94, e.status.batteryR)
        assertEquals(BudsProtocol.Placement.WEARING, e.status.placementL)
        assertEquals(BudsProtocol.Placement.IDLE, e.status.placementR)
        assertEquals(null, e.status.batteryCase)          // 101 = "not available", not 101 %
        assertEquals(1, e.equalizer)                      // Bass boost
        assertEquals(5, e.touchL); assertEquals(6, e.touchR)
        assertTrue(e.anc); assertTrue(e.seamless)
        assertEquals(true, e.relieveAmbient); assertEquals(16, e.stereoBalance); assertEquals(true, e.callPathControl)
        assertEquals(0, e.colorL); assertEquals(0, e.colorR)
    }

    @Test fun extendedStatusColour() {
        // Mystic Bronze = 280 = 0x0118, stored little-endian at bytes 14-15 (left) and 16-17 (right)
        val p = bytes(9, 0, 97, 94, 1, 0, 0x12, 101, 0, 1, 0, 0x56, 1, 0, 0x18, 1, 0x18, 1, 0, 0, 3, 1, 16, 0, 1)
        val e = BudsProtocol.parseExtendedStatus(p)!!
        assertEquals(280, e.colorL); assertEquals(280, e.colorR)
    }

    @Test fun caseBatteryValidValueKept() {
        val s = BudsProtocol.parseStatus(bytes(9, 80, 81, 1, 0, 0x33, 64))!!
        assertEquals(64, s.batteryCase)
        assertEquals(BudsProtocol.Placement.IN_CASE, s.placementL)
        assertEquals(null, BudsProtocol.parseStatus(bytes(9, 80, 81, 1, 0, 0x33, 0))!!.batteryCase)
    }

    @Test fun versionDecoding() {
        val v = BudsProtocol.parseVersions(bytes(0x11, 0x11, 1, 0x56, 10, 1, 0x56, 10, 0x2a, 0x2a))!!
        assertEquals("rev1.1", v.hardwareL)
        assertEquals("R180XXU0ATGA", v.firmwareL)   // year index 5 = T, month 6 = G, release 10 = A
    }

    @Test fun selfTestAllPassAndOneFail() {
        assertTrue(BudsProtocol.parseSelfTest(bytes(0, 0, 0, 0))!!.all { it.second })
        val r = BudsProtocol.parseSelfTest(bytes(0, 0x60, 0, 0))!!   // bits 13+14 = proximity L+R failed
        assertEquals(listOf("Proximity sensor (left)", "Proximity sensor (right)"), r.filter { !it.second }.map { it.first })
    }

    @Test fun batteryDetailsBudsLiveLayout() {
        val p = ByteArray(80)
        fun put16(i: Int, v: Int) { p[i] = v.toByte(); p[i + 1] = (v shr 8).toByte() }
        put16(3 + 35, 344); put16(3 + 37, 341)   // 34.4 °C, 34.1 °C
        put16(3 + 41, 407); put16(3 + 47, 406)   // 4.07 V, 4.06 V
        val d = BudsProtocol.parseBatteryDetails(p)!!
        assertTrue(abs(d.tempL - 34.4) < 1e-9 && abs(d.tempR - 34.1) < 1e-9)
        assertTrue(abs(d.voltL - 4.07) < 1e-9 && abs(d.voltR - 4.06) < 1e-9)
    }

    // ------------------------------------------------------------ battery history

    private fun be(min: Int, l: Int, r: Int, pl: Int = 1, pr: Int = 1) =
        BatteryHistory.Entry(min * 60_000L, l, r, null, pl, pr)

    @Test fun drainPerHourWhileWorn() {
        // 2 hours in both ears: left 100 -> 80, right 100 -> 60
        val list = (0..12).map { be(it * 10, 100 - it * 20 / 12, 100 - it * 40 / 12) }
        val s = BatteryHistory.stats(list)
        assertTrue("left ${s.perHourL}", abs(s.perHourL!! - 10.0) < 1.0)
        assertTrue("right ${s.perHourR}", abs(s.perHourR!! - 20.0) < 1.0)
    }

    @Test fun drainIgnoresCaseTimeChargingAndGaps() {
        val list = listOf(
            be(0, 90, 90), be(30, 80, 80),                 // worn 30 min: -10 each
            be(40, 80, 80, pl = 3, pr = 3), be(60, 95, 95, pl = 3, pr = 3),   // in case, charging
            be(300, 95, 95), be(330, 85, 85),              // 4 h gap (app not running) then worn 30 min
        )
        val s = BatteryHistory.stats(list)
        assertTrue(abs(s.wornHoursL - 1.0 - 10.0 / 60) < 0.01)    // 30 + 10 (until put in case) + 30 min
        assertTrue("${s.perHourL}", abs(s.perHourL!! - 20.0 / (1.0 + 10.0 / 60)) < 0.1)
    }

    @Test fun drainNotCountedAcrossPairs() {
        // switching from a pair at 30 % to a fresh pair isn't a drain, and the other way isn't a charge
        val a = "Galaxy Buds Live (0BAE)"; val b = "Galaxy Buds Live (C2B0)"
        val list = listOf(
            BatteryHistory.Entry(0, 90, 90, null, 1, 1, a), BatteryHistory.Entry(30 * 60_000L, 80, 80, null, 1, 1, a),
            BatteryHistory.Entry(31 * 60_000L, 100, 100, null, 1, 1, b), BatteryHistory.Entry(61 * 60_000L, 90, 90, null, 1, 1, b))
        val st = BatteryHistory.stats(list)
        assertEquals(20, st.perHourL!!.roundToInt())
    }

    @Test fun lastReadingForPair() {
        val dir = java.nio.file.Files.createTempDirectory("bh").toFile()
        BatteryHistory.init(dir); BatteryHistory.clear()
        BatteryHistory.record(80, 70, 90, 1, 1, "Galaxy Buds Live (0BAE)", now = 1000)
        BatteryHistory.record(60, 50, 40, 1, 1, "Galaxy Buds Live (C2B0)", now = 2000)
        assertEquals(80, BatteryHistory.last("Galaxy Buds Live (0BAE)")!!.left)
        assertEquals(60, BatteryHistory.last("unknown pair")!!.left)   // falls back to the latest
    }

    @Test fun pairNameRoundTrips() {
        val csv = BatteryHistory.csv(listOf(BatteryHistory.Entry(5, 50, 40, 70, 1, 1, "Galaxy Buds Live (0BAE)")))
        assertTrue(csv, csv.startsWith("time_ms,left,right,case,left_placement,right_placement,pair\n5,50,40,70,1,1,Galaxy Buds Live (0BAE)"))
    }

    @Test fun drainNeedsEnoughTime() = assertEquals(null, BatteryHistory.stats(listOf(be(0, 90, 90), be(5, 89, 89))).perHourL)

    @Test fun oneBudWornAlone() {
        val list = (0..6).map { be(it * 10, 100 - it * 2, 100, pr = 3) }   // right in case
        val s = BatteryHistory.stats(list)
        assertEquals(null, s.perHourR); assertTrue(s.wornHoursR == 0.0); assertTrue(s.perHourL!! > 10)
    }

    // ------------------------------------------------------------ real recordings from the buds

    /** Rows: ms, step, w, x, y, z (calibration recordings shared from the app). */
    private fun recording(name: String): List<DoubleArray> {
        val f = listOf("src/test/resources/$name", "app/src/test/resources/$name").map { java.io.File(it) }.first { it.exists() }
        return f.readLines().filter { it.isNotBlank() }.map { l -> l.split(',').map { it.toDouble() }.toDoubleArray() }
    }

    private fun replay(rows: List<DoubleArray>, mode: GestureDetector.Mode): Pair<List<GestureDetector.Gesture>, Boolean> {
        val det = GestureDetector(); val out = mutableListOf<GestureDetector.Gesture>(); var drift = false
        for (r in rows) {
            det.feed(r[0] / 1000, r[3], r[4], r[5], r[2], mode)?.let { out += it }
            if (det.drifting) drift = true
        }
        return out to drift
    }

    @Test fun goodRecordingIsNotDrift() {
        val (g, drift) = replay(recording("recording_good.csv"), S)
        assertTrue("no drift", !drift)
        assertTrue("the turn and nods are seen: $g", SHAKE in g && NOD in g)
    }

    @Test fun driftingSensorIsCaughtAndIgnored() {
        for (name in listOf("recording_drift1.csv", "recording_drift2.csv")) {
            for (m in listOf(S, D, C)) {
                val (g, drift) = replay(recording(name), m)
                assertTrue("$name: drift noticed", drift)
                assertTrue("$name ($m): no gestures from a spinning sensor: $g", g.isEmpty())
            }
        }
    }

    // ------------------------------------------------------------ jittery samples (as the real buds send)

    /** Like [run], but every other sample is ~1° off (the buds alternate between two readings). */
    private fun runJittery(dur: Double, mode: GestureDetector.Mode,
                           turn: (Double) -> Double = { 0.0 }, nod: (Double) -> Double = { 0.0 }, tilt: (Double) -> Double = { 0.0 },
                           upright: Boolean = true
    ): List<GestureDetector.Gesture> {
        val det = GestureDetector(); val out = mutableListOf<GestureDetector.Gesture>()
        if (upright) det.setUpright(GestureDetector.upOf(base))
        var i = 0
        while (i / 50.0 < dur) {
            val t = i / 50.0
            val j = if (i % 2 == 0) 0.009 else -0.009
            val q = pose(turn(t) + j, nod(t) - j, tilt(t) + j)
            det.feed(t, q[1], q[2], q[3], q[0], mode)?.let { out += it }
            i++
        }
        return out
    }

    @Test fun jitteryStillDoesNothing() { for (m in listOf(D, S, C)) assertEquals(emptyList<Any>(), runJittery(12.0, m)) }

    @Test fun jitteryNodAfterSlowPostureChange() =
        // head slowly drifts ~25° to one side over 6 s (posture), then a normal nod
        assertEquals(listOf(NOD), runJittery(12.0, S, turn = { t -> ramp(t, 1.0, 6.0, 0.0, 0.45) }, nod = dip(8.0, 1, 0.35, 0.5)))

    @Test fun jitteryShakeAfterSlowTilt() =
        assertEquals(listOf(SHAKE), runJittery(12.0, S, tilt = { t -> ramp(t, 1.0, 6.0, 0.0, 0.3) }, turn = osc(8.0, 1, 0.6, 0.7)))

    @Test fun jitteryTiltHangUp() = assertEquals(listOf(TICK, TICK, HANGUP), runJittery(10.0, C, tilt = { hold(it, 3.0, 7.0, 0.5) }))

    @Test fun nodAfterSlowlyLookingDown() =
        assertEquals(listOf(NOD), runJittery(12.0, S, nod = { t -> ramp(t, 1.0, 5.0, 0.0, 0.3) + dip(8.0, 1, 0.35, 0.5)(t) }))

    @Test fun nodWhileHeadRestsTilted() =
        // head leaning a little to one side (resting on a hand), then a nod
        assertEquals(listOf(NOD), runJittery(12.0, S, tilt = { t -> ramp(t, 1.0, 2.0, 0.0, 0.35) }, nod = dip(8.0, 1, 0.35, 0.5)))

    @Test fun modestTiltHeldStillHangsUp() =
        // a modest tilt (~18°) held perfectly still for 4 s – as in a real call
        assertEquals(listOf(TICK, TICK, HANGUP), runJittery(10.0, C, tilt = { hold(it, 3.0, 7.5, 0.31) }))

    @Test fun tiltHeldWhileHeadSagsStillHangsUp() =
        // as in the user's call: tilt to ~25°, then the head slowly sags back to ~15° over 3 s
        assertEquals(listOf(TICK, TICK, HANGUP),
            runJittery(10.0, C, tilt = { t -> if (t < 3.0) 0.0 else if (t < 3.3) 0.44 else maxOf(0.16, 0.44 - (t - 3.3) * 0.09) }))

    @Test fun slowTiltIntoPositionStillCounts() =
        // tilting slowly (over ~1.5 s) instead of a quick move
        assertEquals(listOf(TICK, TICK, HANGUP), runJittery(12.0, C, tilt = { t -> if (t < 8.0) ramp(t, 3.0, 1.5, 0.0, 0.4) else 0.0 }))

    @Test fun answerByNodThenTiltRightAwayHangsUp() {
        // nod to answer at 3 s; the call starts 0.4 s later; tilt straight away
        val det = GestureDetector(); val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 50.0 < 12.0) {
            val t = i / 50.0
            val mode = if (t < 3.9) S else C
            val q = pose(0.0, dip(3.0, 1, 0.35, 0.5)(t), hold(t, 3.9, 8.5, 0.45))
            det.feed(t, q[1], q[2], q[3], q[0], mode)?.let { out += it }
            i++
        }
        assertEquals(listOf(NOD, TICK, TICK, HANGUP), out)
    }

    @Test fun twoSecondHoldHangsUpAfterOneBeep() {
        val det = GestureDetector().apply { setHangUpSeconds(2) }
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 50.0 < 10.0) {
            val t = i / 50.0; val q = pose(0.0, 0.0, hold(t, 3.0, 7.0, 0.45))
            det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }; i++
        }
        assertEquals(listOf(TICK, HANGUP), out)
    }

    @Test fun smallTiltAsInRealCallHangsUp() =
        // the user's 21:48 call: tilts of ~15° (0.25–0.29) never reached the old 0.30 threshold
        assertEquals(listOf(TICK, TICK, HANGUP), runJittery(10.0, C, tilt = { hold(it, 3.0, 7.0, 0.27) }))

    @Test fun headResting7DegreesDoesNotHangUp() =
        assertEquals(emptyList<Any>(), runJittery(12.0, C, tilt = { hold(it, 2.0, 11.0, 0.12) }))

    @Test fun straighteningUpAfterLeaningRightDoesNotHangUp() =
        // lean right ~14° for 20 s (the app gets used to it), then come back to upright: relative
        // to the lean that looks like a left tilt, but the head is only upright again
        assertEquals(emptyList<Any>(), runJittery(75.0, C, tilt = { t -> if (t < 66.0) stepLean(t) else ramp(t, 66.0, 0.4, stepLean(66.0), 0.0) }))

    // leaning right a little more every 15 s: 4°, 8°, 12°, 16°
    private fun stepLean(t: Double) = (0 until 4).sumOf { k -> ramp(t, 2.0 + 15.0 * k, 0.5, 0.0, -0.07) }

    @Test fun leaningRightThenRealLeftTiltHangsUp() =
        // after the same lean, a real tilt to the left of upright still works
        assertEquals(listOf(TICK, TICK, HANGUP), runJittery(76.0, C, tilt = { t -> if (t < 66.0) stepLean(t) else ramp(t, 66.0, 0.6, stepLean(66.0), 0.25) }))

    @Test fun withoutCalibrationStraighteningUpStillDoesNotHangUp() =
        assertEquals(emptyList<Any>(), runJittery(75.0, C, upright = false, tilt = { t -> if (t < 66.0) stepLean(t) else ramp(t, 66.0, 0.4, stepLean(66.0), 0.0) }))

    @Test fun withoutCalibrationTiltStillHangsUp() =
        assertEquals(listOf(TICK, TICK, HANGUP), runJittery(10.0, C, upright = false, tilt = { hold(it, 3.0, 7.0, 0.27) }))

    @Test fun touchingABudCancelsTheTilt() {
        // a tilt starts, then the bud is touched (pushed in the ear): no hang-up
        val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base))
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 50.0 < 10.0) {
            val t = i / 50.0
            if (i == 50 * 4 + 25) det.touched()   // after the first beep
            val q = pose(0.0, 0.0, hold(t, 3.0, 8.0, 0.3))
            det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }
            i++
        }
        assertEquals(listOf(TICK, CANCEL), out)
    }

    @Test fun budPushedToATiltedPositionDoesNotHangUp() {
        // touching the bud turns it 0.3 rad in the ear and it stays there
        val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base))
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 50.0 < 12.0) {
            val t = i / 50.0
            if (i == 50 * 3) det.touched()
            val q = pose(0.0, 0.0, ramp(t, 3.0, 0.3, 0.0, 0.3))
            det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }
            i++
        }
        assertEquals(emptyList<Any>(), out)
    }

    @Test fun wrongRestingPoseAfterSpinDoesNotHangUp() {
        // the sensor spins, then settles 1.6 rad away from where it stopped (as in the log)
        val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base))
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 50.0 < 30.0) {
            val t = i / 50.0
            val q = when {
                t < 2.0 -> pose(0.0, 0.0, 0.0)
                t < 12.0 -> pose(2.0 * (t - 2.0), 0.0, 0.0)           // spinning round the vertical
                t < 12.5 -> pose(20.0, 0.0, 1.6 * (t - 12.0) / 0.5)  // jumps back afterwards
                else -> pose(20.0, 0.0, 1.6)
            }
            det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }
            i++
        }
        assertEquals(emptyList<Any>(), out)
    }

    @Test fun uprightFromAnotherSessionUpsideDownStillHangsUp() {
        // seen with one pair: the saved upright was ~180° off in the next session ("from upright 3.14")
        val det = GestureDetector(); det.setUpright(GestureDetector.upOf(base).map { -it }.toDoubleArray())
        val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 50.0 < 10.0) {
            val t = i / 50.0
            val q = pose(0.0, 0.0, hold(t, 3.0, 7.0, 0.27))
            det.feed(t, q[1], q[2], q[3], q[0], C)?.let { out += it }
            i++
        }
        assertEquals(listOf(TICK, TICK, HANGUP), out)
    }

    @Test fun nodRightAfterAShakeCounts() =
        // paused by mistake, then nod straight away to play again (used to need ~2 s)
        assertEquals(listOf(SHAKE, NOD), run(8.0, S, turn = osc(3.0, 1, 0.6, 0.7), nod = dip(3.75, 1, 0.35, 0.5)))


    @Test fun vigorousShakingIsNotSpinning() {
        // shaking hard, with some nodding mixed in, for 6 s: must not look like the sensor spinning
        val det = GestureDetector()
        var i = 0; var everDrifting = false
        while (i / 50.0 < 10.0) {
            val t = i / 50.0
            val a = if (t in 2.0..8.0) 0.7 * kotlin.math.sin(2 * Math.PI * 2.0 * t) else 0.0
            val b = if (t in 2.0..8.0) 0.35 * kotlin.math.cos(2 * Math.PI * 2.0 * t) else 0.0
            val q = pose(a, b, 0.0)
            det.feed(t, q[1], q[2], q[3], q[0], S)
            everDrifting = everDrifting || det.drifting
            i++
        }
        assertTrue("shaking was taken for a spinning sensor", !everDrifting)
    }

    // Walking: the head bobs up and down with each step (~1.8 steps/s), sways side to side with
    // each stride, and the body slowly turns along the path.
    private fun walkNod(t: Double) = 0.07 * sin(2 * PI * 1.8 * t) + 0.04 * sin(2 * PI * 0.37 * t)
    private fun walkTurn(t: Double) = 0.12 * sin(2 * PI * 0.9 * t) + 0.25 * sin(2 * PI * 0.05 * t)

    private fun walkingTrials(gesture: (Double) -> Pair<Double, Double>): Int =
        (0 until 10).count { k ->
            val g0 = 8.0 + k * 0.13
            val out = run(14.0, S,
                turn = { t -> walkTurn(t) + gesture(t - g0).first },
                nod = { t -> walkNod(t) + gesture(t - g0).second })
            val want = if (gesture(0.25).second != 0.0) NOD else SHAKE
            out.contains(want)
        }

    @Test fun nodWhileWalking() {
        val nod = dip(0.0, 1, 0.30, 0.55)
        val n = walkingTrials { t -> 0.0 to nod(t) }
        println("  nods caught while walking: $n/10")
        assertTrue("only $n/10 nods caught while walking", n >= 8)
    }

    @Test fun shakeWhileWalking() {
        val sh = osc(0.0, 1, 0.5, 0.6)
        val n = walkingTrials { t -> sh(t) to 0.0 }
        println("  shakes caught while walking: $n/10")
        assertTrue("only $n/10 shakes caught while walking", n >= 8)
    }

    @Test fun glanceIsReportedAsNearMiss() {
        // looking to one side and back isn't a shake, but the log says why
        val det = GestureDetector(); val glance = dip(3.0, 1, 0.6, 0.8)
        var miss: String? = null; val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 20.0 < 8.0) {
            val t = i / 20.0; val q = pose(glance(t), 0.0, 0.0)
            det.feed(t, q[1], q[2], q[3], q[0], S)?.let { out += it }
            det.nearMiss?.let { miss = it; det.nearMiss = null }
            i++
        }
        println("  $miss")
        assertTrue("glance counted: $out", out.isEmpty())
        assertTrue("no near miss reported", miss?.startsWith("Shake not counted: only turned one way") == true)
    }

    // As in the 9 Dec log: walking while the buds report the head turning one way in bursts
    // (1 rad/s for 4 s, then 2 s straight – 8 s on end is the sensor fault, caught separately).
    private fun bursts(t: Double, r: Double): Double { val c = kotlin.math.floor(t / 6.0); val p = t - c * 6.0; return r * (c * 4.0 + minOf(p, 4.0)) }

    /** Turned by [big] (radians, can be several turns), then the small walk / gesture moves. */
    private fun runTurning(dur: Double, big: (Double) -> Double, turn: (Double) -> Double, nod: (Double) -> Double): List<GestureDetector.Gesture> {
        val det = GestureDetector(); val out = mutableListOf<GestureDetector.Gesture>()
        det.setUpright(GestureDetector.upOf(base))
        var i = 0
        while (i / 20.0 < dur) {
            val t = i / 20.0
            val small = pose(turn(t), nod(t), 0.0)            // base × small moves
            val conjBase = doubleArrayOf(base[0], -base[1], -base[2], -base[3])
            val q = mulQ(mulQ(base, axisAngle(GestureDetector.TURN_LEFT, big(t))), mulQ(conjBase, small))
            det.feed(t, q[1], q[2], q[3], q[0], S)?.let { out += it }
            i++
        }
        return out
    }

    @Test fun shakeWhileTurningSteadily() {
        val sh = osc(0.0, 1, 0.5, 0.6)
        val n = (0 until 10).count { k ->
            val g0 = 7.0 + k * 0.29
            runTurning(14.0, { bursts(it, 1.0) }, { t -> walkTurn(t) + sh(t - g0) }, ::walkNod).contains(SHAKE)
        }
        println("  shakes caught while turning steadily: $n/10")
        assertTrue("only $n/10", n >= 8)
    }

    @Test fun nodWhileTurningSteadily() {
        val nd = dip(0.0, 1, 0.30, 0.55)
        val n = (0 until 10).count { k ->
            val g0 = 7.0 + k * 0.29
            runTurning(14.0, { bursts(it, 1.0) }, ::walkTurn, { t -> walkNod(t) + nd(t - g0) }).contains(NOD)
        }
        println("  nods caught while turning steadily: $n/10")
        assertTrue("only $n/10", n >= 8)
    }

    @Test fun turningSteadilyIsNoGesture() {
        val out = runTurning(60.0, { bursts(it, 1.0) }, ::walkTurn, ::walkNod)
        assertTrue("steady turning made $out", out.isEmpty())
    }

    @Test fun walkingAloneIsNoGesture() {
        val out = run(60.0, S, turn = ::walkTurn, nod = ::walkNod)
        assertTrue("walking made $out", out.isEmpty())
    }

    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test fun holdTicksDecoded() {
        // from the 9 Dec log: touched (4), held (5), still held every second (7), a tap (1)
        assertEquals(null, BudsProtocol.parseHoldTick(hex("01 04 00 31 00 60 ea d3 27 2c 13 a0 06 00 0b 00 02 18 03 da 43 eb 3a 20 e4")))
        assertEquals(false, BudsProtocol.parseHoldTick(hex("01 05 00 31 00 3f 70 00 00 2c 13 80 05 01 40 00 02 00 00 da 43 eb 3a 0c e4")))
        assertEquals(false, BudsProtocol.parseHoldTick(hex("01 07 00 31 00 3f 70 00 00 2c 13 e0 05 01 40 00 01 00 00 da 43 eb 3a 0c e4")))
        assertEquals(true, BudsProtocol.parseHoldTick(hex("00 07 01 00 00 00 00 00 00 2c 13 e0 05 01 0b 00 01 00 00 da 43 eb 3a 00 00")))
        assertEquals(null, BudsProtocol.parseHoldTick(hex("00 01 01 00 00 00 00 00 00 2c 13 20 20 01 64 01 32 00 3c 00 00 00 00 00 00")))
    }

    @Test fun tapsDecodedFromRealSignals() {
        // from the logs: right double tap, left triple tap, right single tap, and touch & hold stages
        assertEquals(BudsProtocol.Tap(false, 2), BudsProtocol.parseTap(hex("01 02 01 00 00 00 00 00 00 2c 13 40 20 02 64 02 48 00 3c 40 00 22 00 00 00")))
        assertEquals(BudsProtocol.Tap(true, 3), BudsProtocol.parseTap(hex("00 03 00 00 00 00 00 00 00 2c 13 60 20 03 64 03 5b 00 3c 54 00 21 33 00 1c")))
        assertEquals(BudsProtocol.Tap(false, 1), BudsProtocol.parseTap(hex("01 01 01 00 00 00 00 00 00 2c 13 20 20 01 64 01 51 00 3c 00 00 00 00 00 00")))
        assertEquals(null, BudsProtocol.parseTap(hex("01 04 01 31 00 3f 70 00 00 2c 13 a0 05 01 40 00 01 00 00 da 43 eb 3a e4 e3")))
        assertEquals(null, BudsProtocol.parseTap(hex("01 05 01 31 00 3f 70 00 00 2c 13 80 05 01 40 00 01 00 00 da 43 eb 3a e4 e3")))
        assertEquals(null, BudsProtocol.parseTap(hex("01 07 01 31 00 02 a0 00 00 2c 13 e0 05 01 40 00 01 00 00 da 43 eb 3a 1c e3")))
    }
}
