package dev.budsgestures

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.*

/**
 * Hours of ordinary head movement, none of it a gesture. On 31 Dec shakes that were only looking
 * round paused the music about once a minute; this model does the same to that version (over 300
 * an hour when restless), so a detector that stays quiet here should stay quiet in real life.
 */
/** A person's head: turns between places to look at, with nod/tilt mixed in, walking, drift and sensor jitter. */
private class Head(seed: Long, val kind: String) {
    val r = Random(seed)
    val base = doubleArrayOf(0.0035, 0.7647, -0.6279, -0.1319)
    fun mul(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0]*b[0]-a[1]*b[1]-a[2]*b[2]-a[3]*b[3], a[0]*b[1]+a[1]*b[0]+a[2]*b[3]-a[3]*b[2], a[0]*b[2]-a[1]*b[3]+a[2]*b[0]+a[3]*b[1], a[0]*b[3]+a[1]*b[2]-a[2]*b[1]+a[3]*b[0])
    class Move(val t0: Double, val d: Double, val a: DoubleArray, val b: DoubleArray)
    var m = Move(0.0, 0.1, DoubleArray(3), DoubleArray(3)); var next = 0.5
    val walk = kind == "walking" || kind == "running"; val f = if (kind == "running") 1.4 else 0.9
    // per activity: middle dwell between looks (s), typical turn (rad), typical dip (rad)
    val dw: Double; val tu: Double; val di: Double
    init { val (x, y, z) = when (kind) { "talking" -> Triple(0.45, 0.35, 0.10); "looking round" -> Triple(0.55, 0.60, 0.12); "restless" -> Triple(0.22, 0.55, 0.15); "walking" -> Triple(0.8, 0.5, 0.10); "running" -> Triple(1.0, 0.45, 0.10)
        "chores" -> Triple(0.4, 0.6, 0.35); "in bed" -> Triple(4.0, 0.5, 0.3); else -> Triple(3.0, 0.25, 0.12) }; dw = x; tu = y; di = z }
    fun at(t: Double): DoubleArray { val s = ((t - m.t0) / m.d).coerceIn(0.0, 1.0); val k = s*s*s*(10 - 15*s + 6*s*s); return DoubleArray(3) { m.a[it] + (m.b[it] - m.a[it]) * k } }
    fun sample(t: Double, extra: DoubleArray = DoubleArray(3)): DoubleArray {
        while (t >= next) {
            val p = at(t)
            val home = r.nextDouble() < 0.45
            val g = -ln(1 - r.nextDouble() * 0.97) * tu * (if (r.nextBoolean()) 1 else -1)
            val yaw = if (home) r.nextGaussian() * 0.06 else (p[0] * 0.3 + g).coerceIn(-1.4, 1.4)
            val to = doubleArrayOf(yaw, if (home) r.nextGaussian() * 0.04 else (r.nextGaussian() * di + abs(yaw) * 0.08).coerceIn(-0.7, 0.9), r.nextGaussian() * 0.06 + yaw * 0.06)
            val amp = sqrt((0..2).sumOf { (to[it] - p[it]).pow(2) })
            val d = (0.20 + 0.28 * amp) * exp(r.nextGaussian() * 0.25)
            m = Move(t, d, p, to); next = t + d + dw * exp(r.nextGaussian() * 0.8)
        }
        val h = at(t); val j = if ((t * 50).roundToInt() % 2 == 0) 0.008 else -0.008
        val y = h[0] + extra[0] + j + (if (walk) 0.07 * sin(2*PI*f*t) + 0.25 * sin(2*PI*t/23) else 0.0)
        val n = h[1] + extra[1] - j + (if (walk) (if (kind == "running") 0.09 else 0.035) * sin(4*PI*f*t) else 0.0); val l = h[2] + extra[2]
        val v = DoubleArray(3) { GestureDetector.TURN_LEFT[it]*y + GestureDetector.NOD_DOWN[it]*n + GestureDetector.TILT_LEFT[it]*l }
        val a = sqrt(v.sumOf { it*it }); val q = if (a < 1e-9) doubleArrayOf(1.0,0.0,0.0,0.0) else doubleArrayOf(cos(a/2), v[0]/a*sin(a/2), v[1]/a*sin(a/2), v[2]/a*sin(a/2))
        return mul(mul(base, q), doubleArrayOf(1.0, r.nextGaussian()*.003, r.nextGaussian()*.003, r.nextGaussian()*.003))
    }
}

class EverydayMovementTest {
    private val kinds = listOf("talking", "looking round", "restless", "chores", "walking", "running", "sitting", "in bed")

    /** Gestures counted in [minutes] of moving about, for one sensitivity level (0-4). */
    private fun counted(kind: String, minutes: Int, level: Int, nodCount: Int, seed: Long): List<GestureDetector.Gesture> {
        val head = Head(seed, kind); val det = GestureDetector()
        det.setThresholds(NODS[level], SHAKES[level]); det.shakeSwings = SWINGS[level]
        det.nodCount = nodCount; det.ignoreAfterTurn = true
        return (0 until minutes * 60 * 50).mapNotNull { i ->
            val q = head.sample(i * 0.02); det.feed(i * 0.02, q[1], q[2], q[3], q[0], GestureDetector.Mode.SINGLE)
        }
    }

    @Test fun movingAboutHardlyEverPauses() {
        for (level in listOf(2, 3)) {
            val n = kinds.sumOf { k -> counted(k, 30, level, 2, 100L + level).count { it == GestureDetector.Gesture.SHAKE } }
            println("  accidental shakes in 4 hours of moving about, level $level: $n")
            assertTrue("$n", n <= 2)
        }
    }
    @Test fun movingAboutHardlyEverStartsMusic() {
        val n = kinds.sumOf { k -> counted(k, 30, 2, 2, 200L).count { it == GestureDetector.Gesture.NOD } }
        println("  accidental double nods in 4 hours of moving about: $n")
        assertTrue("$n", n <= 8)
    }

    private companion object {
        val NODS = listOf(0.32, 0.25, 0.18, 0.15, 0.13)      // as in Settings
        val SHAKES = listOf(0.65, 0.50, 0.35, 0.30, 0.25)
        val SWINGS = listOf(5, 4, 4, 4, 3)
    }
}
