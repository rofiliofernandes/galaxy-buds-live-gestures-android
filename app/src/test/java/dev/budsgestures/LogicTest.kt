package dev.budsgestures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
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

    // ------------------------------------------------------------ gestures

    private val rng = java.util.Random(1)
    private fun wrap(a: Double) = atan2(sin(a), cos(a))
    private fun run(dur: Double, r: (Double) -> Double, p: (Double) -> Double): List<GestureDetector.Gesture> {
        val det = GestureDetector(); val out = mutableListOf<GestureDetector.Gesture>()
        var i = 0
        while (i / 20.0 < dur) {
            val t = i / 20.0
            det.feed(t, wrap(r(t) + rng.nextGaussian() * 0.01), p(t) + rng.nextGaussian() * 0.01)?.let { out += it }
            i++
        }
        return out
    }
    private val r0 = 2.95; private val p0 = 0.2
    private fun osc(t0: Double, n: Int, a: Double, per: Double) =
        { t: Double -> if (t in t0..t0 + n * per) a * sin(2 * PI * (t - t0) / per) else 0.0 }
    private fun dip(t0: Double, n: Int, a: Double, per: Double) =
        { t: Double -> if (t in t0..t0 + n * per) -a * sin(PI * (t - t0) / per).pow(2) else 0.0 }

    @Test fun stillDoesNothing() = assertEquals(emptyList<Any>(), run(10.0, { r0 }, { p0 }))
    @Test fun doubleShake() = assertEquals(listOf(GestureDetector.Gesture.SHAKE), run(8.0, { r0 + osc(3.0, 2, 0.8, 0.6)(it) }, { p0 }))
    @Test fun doubleNod() = assertEquals(listOf(GestureDetector.Gesture.NOD), run(8.0, { r0 }, { p0 + dip(3.0, 2, 0.35, 0.5)(it) }))
    @Test fun singleNodIgnored() = assertEquals(emptyList<Any>(), run(8.0, { r0 }, { p0 + dip(3.0, 1, 0.35, 0.5)(it) }))
    @Test fun singleNodOvershootIgnored() = assertEquals(emptyList<Any>(), run(8.0, { r0 }, { p0 + osc(3.0, 1, 0.3, 0.6)(it) }))
    @Test fun lookingAsideIgnored() = assertEquals(emptyList<Any>(), run(10.0, { r0 + if (it > 3 && it < 6) -1.0 else 0.0 }, { p0 }))

    @Test fun usersRecordedShake() {
        val video = listOf(0.2 to 2.25, 0.3 to 2.25, 0.8 to 3.03, 1.0 to 3.07, 1.2 to 2.23, 1.3 to 1.38, 1.6 to 1.00,
            1.8 to 1.65, 1.9 to 2.60, 2.0 to -3.03, 2.2 to -2.99, 2.6 to 1.16, 2.7 to 1.03, 2.8 to 1.02)
        val det = GestureDetector()
        assertEquals(GestureDetector.Gesture.SHAKE, video.firstNotNullOfOrNull { (t, r) -> det.feed(t, r, 0.15) })
    }

    // ------------------------------------------------------------ calls

    @Test fun callButtonLabels() {
        assertEquals(CallButton.ANSWER, classifyCallButton("Answer"))
        assertEquals(CallButton.DECLINE, classifyCallButton("Decline"))
        assertEquals(CallButton.HANG_UP, classifyCallButton("Hang up"))
        assertEquals(CallButton.HANG_UP, classifyCallButton("End call"))
        assertEquals(CallButton.OTHER, classifyCallButton("Mute"))
        assertEquals(CallButton.OTHER, classifyCallButton("Speaker"))
    }

    @Test fun hangUpNeedsTwoHolds() {
        val h = HangupConfirmer()
        assertEquals(HangupConfirmer.Result.ASK, h.hold(10.0))
        assertEquals(HangupConfirmer.Result.HANG_UP, h.hold(12.0))
    }

    @Test fun secondHoldTooLateAsksAgain() {
        val h = HangupConfirmer()
        assertEquals(HangupConfirmer.Result.ASK, h.hold(10.0))
        assertEquals(HangupConfirmer.Result.ASK, h.hold(14.0))
    }

    @Test fun adjustingBudIsIgnoredAndCancels() {
        val h = HangupConfirmer()
        assertEquals(HangupConfirmer.Result.ASK, h.hold(10.0))
        h.wearChanged(11.0)                                          // bud slipped / pushed back
        assertEquals(HangupConfirmer.Result.IGNORED, h.hold(11.5))   // hold while adjusting
        assertEquals(HangupConfirmer.Result.ASK, h.hold(13.0))       // pending confirm was cancelled
    }
}
