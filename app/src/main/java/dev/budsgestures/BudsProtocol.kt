package dev.budsgestures

/**
 * Minimal implementation of the Galaxy Buds Live / Buds+ "SPP" message protocol,
 * based on the open-source Galaxy Buds Client (timschneeb/GalaxyBudsClient, GPL-3.0).
 *
 * Frame:  SOM(0xFD) | header(2, LE) | msgId(1) | payload(n) | crc16(2, LE) | EOM(0xDD)
 * header: (size = 1 + n + 2) in the low 10 bits, 0x1000 = response, 0x2000 = fragment
 * crc16:  CRC-16/XMODEM over msgId + payload
 *
 * Pure Kotlin (no Android imports) so it can be unit-tested on a plain JVM.
 */
object BudsProtocol {
    const val SOM = 0xFD
    const val EOM = 0xDD

    // Message ids
    const val STATUS_UPDATED = 96
    const val EXTENDED_STATUS_UPDATED = 97
    const val SET_SPATIAL_AUDIO = 124
    const val MANAGER_INFO = 136
    const val LOCK_TOUCHPAD = 144              // payload: 1 = locked, 0 = unlocked
    const val TOUCH_UPDATED = 145              // sent by buds: payload[0] = locked
    const val SET_TOUCHPAD_OPTION = 146
    const val SET_TOUCHPAD_OTHER_OPTION = 147   // sent by buds when "touch & hold = Other" fires
    const val SPATIAL_AUDIO_DATA = 194
    const val SPATIAL_AUDIO_CONTROL = 195

    const val DEBUG_GET_ALL_DATA = 38             // voltages, temperatures, … (as Galaxy Buds Client's home page)
    const val VERSION_INFO = 99
    const val RESET = 80
    const val SET_CALL_PATH_CONTROL = 110
    const val PAIRING_MODE = 114
    const val EQUALIZER = 134
    const val SET_HEARING_ENHANCEMENTS = 143      // stereo balance 0..32 (16 = centre)
    const val SET_NOISE_REDUCTION = 152
    const val NOISE_REDUCTION_MODE_UPDATE = 155   // buds report ANC changes made by touch
    const val PASS_THROUGH = 159                  // "relieve pressure with ambient sound"
    const val FIND_MY_EARBUDS_START = 160
    const val FIND_MY_EARBUDS_STOP = 161
    const val MUTE_EARBUD = 162
    const val MUTE_EARBUD_STATUS_UPDATED = 163
    const val SELF_TEST = 171
    const val SET_SEAMLESS_CONNECTION = 175

    // SPATIAL_AUDIO_CONTROL payloads
    const val SPATIAL_ATTACH = 0
    const val SPATIAL_DETACH = 1
    const val SPATIAL_KEEPALIVE = 4
    const val SPATIAL_ATTACH_OK = 2
    const val SPATIAL_DETACH_OK = 3

    // SPATIAL_AUDIO_DATA event ids
    const val DATA_GRV = 32      // head orientation quaternion
    const val DATA_WEAR_ON = 33
    const val DATA_WEAR_OFF = 34
    const val DATA_SENSOR_STUCK = 36

    // Buds Live touch & hold option bytes
    const val TOUCH_VOICE_ASSISTANT = 1
    const val TOUCH_ANC = 2
    const val TOUCH_VOLUME = 3
    const val TOUCH_OTHER_L = 5
    const val TOUCH_OTHER_R = 6

    private val CRC_TABLE = IntArray(256) { i ->
        var crc = i shl 8
        repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1 }
        crc and 0xFFFF
    }

    fun crc16(data: ByteArray, len: Int = data.size): Int {
        var crc = 0
        for (i in 0 until len) {
            crc = CRC_TABLE[((crc ushr 8) xor data[i].toInt()) and 0xFF] xor (crc shl 8)
            crc = crc and 0xFFFF
        }
        return crc
    }

    fun encode(id: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val size = 1 + payload.size + 2
        val out = ByteArray(1 + 2 + size + 1)
        out[0] = SOM.toByte()
        out[1] = (size and 0xFF).toByte()
        out[2] = ((size ushr 8) and 0xFF).toByte()
        out[3] = id.toByte()
        payload.copyInto(out, 4)
        val crcData = ByteArray(1 + payload.size)
        crcData[0] = id.toByte()
        payload.copyInto(crcData, 1)
        val crc = crc16(crcData)
        out[4 + payload.size] = (crc and 0xFF).toByte()
        out[5 + payload.size] = ((crc ushr 8) and 0xFF).toByte()
        out[out.size - 1] = EOM.toByte()
        return out
    }

    fun encode(id: Int, vararg payload: Int) = encode(id, ByteArray(payload.size) { payload[it].toByte() })

    class Message(val id: Int, val payload: ByteArray)

    /** Accumulates raw bytes from the socket and yields complete, valid messages. */
    class Decoder {
        private val MAX_SIZE = 256
        private var buf = ByteArray(4096)
        private var len = 0

        fun feed(data: ByteArray, count: Int = data.size): List<Message> {
            if (len + count > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, len + count))
            data.copyInto(buf, len, 0, count)
            len += count
            val out = ArrayList<Message>()
            while (true) {
                // Find start of message
                var start = 0
                while (start < len && (buf[start].toInt() and 0xFF) != SOM) start++
                drop(start)
                if (len < 6) break
                val header = (buf[1].toInt() and 0xFF) or ((buf[2].toInt() and 0xFF) shl 8)
                val size = header and 0x3FF
                val total = 1 + 2 + size + 1
                // Messages we care about are small; a huge size means we locked onto
                // a stray 0xFD byte, so skip it instead of waiting for data forever.
                if (size < 3 || size > MAX_SIZE) { drop(1); continue }
                if (len < total) break
                val ok = (buf[total - 1].toInt() and 0xFF) == EOM && checkCrc(size)
                if (!ok) { drop(1); continue }
                val id = buf[3].toInt() and 0xFF
                val payload = buf.copyOfRange(4, 4 + size - 3)
                out.add(Message(id, payload))
                drop(total)
            }
            return out
        }

        private fun checkCrc(size: Int): Boolean {
            // CRC over id + payload + crc(swapped to big-endian) must be 0
            val data = ByteArray(size)
            buf.copyInto(data, 0, 3, 3 + size - 2)
            data[size - 2] = buf[3 + size - 1]
            data[size - 1] = buf[3 + size - 2]
            return crc16(data) == 0
        }

        private fun drop(n: Int) {
            if (n <= 0) return
            buf.copyInto(buf, 0, n, len)
            len -= n
        }
    }

    /** GRV payload -> quaternion (x, y, z, w), or null. */
    fun parseGrv(payload: ByteArray): FloatArray? {
        if (payload.isEmpty() || (payload[0].toInt() and 0xFF) != DATA_GRV || payload.size < 1 + 9) return null
        return FloatArray(4) { i ->
            val lo = payload[1 + i * 2].toInt() and 0xFF
            val hi = payload[2 + i * 2].toInt()
            ((hi shl 8) or lo).toShort() / 10000f
        }
    }

    /** Same formulas as Galaxy Buds Client's ToRollPitchYaw. Returns (roll, pitch). */
    fun rollPitch(q: FloatArray): Pair<Double, Double> {
        val x = q[0].toDouble(); val y = q[1].toDouble(); val z = q[2].toDouble(); val w = q[3].toDouble()
        val roll = Math.atan2(2.0 * (z * y + w * x), 1.0 - 2.0 * (x * x + y * y))
        val pitch = Math.asin((2.0 * (y * w - z * x)).coerceIn(-1.0, 1.0))
        return roll to pitch
    }

    // ------------------------------------------------------------------ status decoding (Buds Live)

    /** Placement of one earbud. */
    enum class Placement(val label: String) {
        DISCONNECTED("Not connected"), WEARING("In ear"), IDLE("Out of ear"), IN_CASE("In case"), CLOSED_CASE("In case");
        companion object { fun of(v: Int) = entries.getOrElse(v) { DISCONNECTED } }
    }

    val EQ_PRESETS = listOf("Off", "Bass boost", "Soft", "Dynamic", "Clear", "Treble boost")

    data class Status(
        val revision: Int,
        val batteryL: Int,
        val batteryR: Int,
        val placementL: Placement,
        val placementR: Placement,
        /** null when the buds report the case level as unavailable (0 or above 100) */
        val batteryCase: Int?,
    )

    data class ExtendedStatus(
        val status: Status,
        val equalizer: Int,             // 0 = off, 1..5 = preset
        val touchLocked: Boolean,
        val touchL: Int, val touchR: Int,
        val anc: Boolean,
        val seamless: Boolean,
        val relieveAmbient: Boolean?,   // revision >= 5
        val stereoBalance: Int?,        // revision >= 7, 0..32
        val callPathControl: Boolean?,  // revision >= 8
        val colorL: Int, val colorR: Int, // device colour IDs (e.g. 278 = Mystic Black), 0 if unknown
    )

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun case(v: Int) = if (v in 1..100) v else null

    /** STATUS_UPDATED (Buds+ and newer layout). */
    fun parseStatus(p: ByteArray): Status? {
        if (p.size < 7) return null
        return Status(u(p, 0), u(p, 1), u(p, 2),
            Placement.of(u(p, 5) shr 4), Placement.of(u(p, 5) and 0x0F), case(u(p, 6)))
    }

    /** EXTENDED_STATUS_UPDATED, Buds Live layout (from Galaxy Buds Client's decoder). */
    fun parseExtendedStatus(p: ByteArray): ExtendedStatus? {
        if (p.size < 20) return null
        val rev = u(p, 0)
        val st = Status(rev, u(p, 2), u(p, 3), Placement.of(u(p, 6) shr 4), Placement.of(u(p, 6) and 0x0F), case(u(p, 7)))
        return ExtendedStatus(
            status = st,
            equalizer = u(p, 9),
            touchLocked = u(p, 10) != 0,
            touchL = u(p, 11) shr 4, touchR = u(p, 11) and 0x0F,
            anc = u(p, 12) == 1,
            seamless = u(p, 19) == 0,
            relieveAmbient = if (rev >= 5 && p.size > 21) u(p, 21) == 1 else null,
            stereoBalance = if (rev >= 7 && p.size > 22) u(p, 22) else null,
            callPathControl = if (rev >= 8 && p.size > 23) u(p, 23) == 0 else null,
            colorL = u(p, 14) or (u(p, 15) shl 8), colorR = u(p, 16) or (u(p, 17) shl 8),
        )
    }

    data class Versions(val hardwareL: String, val hardwareR: String, val firmwareL: String, val firmwareR: String,
                        val touchL: String, val touchR: String)

    /** VERSION_INFO, decoded like Galaxy Buds Client (Buds Live build prefix R180). */
    fun parseVersions(p: ByteArray): Versions? {
        if (p.size < 10) return null
        fun hw(b: Int) = "rev" + (b shr 4).toString(16).uppercase() + "." + (b and 15).toString(16).uppercase()
        val months = "ABCDEFGHIJKL"; val years = "OPQRSTUVWXYZ"; val rel = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        fun sw(i: Int): String {
            val variant = if (u(p, i) == 0) "E" else "U"
            val y = years.getOrNull(u(p, i + 1) shr 4) ?: '?'
            val m = months.getOrNull(u(p, i + 1) and 15) ?: '?'
            val r = rel.getOrNull(u(p, i + 2)) ?: '?'
            return "R180XX${variant}0A$y$m$r"
        }
        return Versions(hw(u(p, 0)), hw(u(p, 1)), sw(2), sw(5), u(p, 8).toString(16), u(p, 9).toString(16))
    }

    /** SELF_TEST result: list of (check name, passed). */
    fun parseSelfTest(p: ByteArray): List<Pair<String, Boolean>>? {
        if (p.size < 4) return null
        val d = u(p, 0) or (u(p, 1) shl 8) or (u(p, 2) shl 16) or (u(p, 3) shl 24)
        fun ok(bit: Int) = (d and (1 shl bit)) == 0
        fun both(name: String, l: Int, r: Int) = name to (ok(l) && ok(r))
        return listOf(
            "Hardware version" to ok(0),
            "Software version" to ok(1),
            "Touch firmware version" to ok(2),
            both("Serial numbers", 3, 4),
            both("Bluetooth addresses", 5, 6),
            "Accelerometer (left)" to (ok(7) && ok(8) && ok(9)),
            "Accelerometer (right)" to (ok(10) && ok(11) && ok(12)),
            "Proximity sensor (left)" to ok(13),
            "Proximity sensor (right)" to ok(14),
            both("Temperature sensors", 15, 16),
            "Battery level, voltage, current (left)" to (ok(17) && ok(18) && ok(19)),
            "Battery level, voltage, current (right)" to (ok(20) && ok(21) && ok(22)),
            both("Case lid (hall) sensors", 23, 24),
        )
    }

    data class BatteryDetails(val tempL: Double, val tempR: Double, val voltL: Double, val voltR: Double,
                              val currentL: Double, val currentR: Double)

    /** DEBUG_GET_ALL_DATA, Buds Live layout (firmware string is 3 bytes, so values start at offset 38). */
    fun parseBatteryDetails(p: ByteArray): BatteryDetails? {
        val o = 3   // firmware-version length for Buds+ / Live / Pro
        if (p.size < o + 51) return null
        fun s16(i: Int) = ((u(p, i)) or (p[i + 1].toInt() shl 8)).toShort().toInt()
        return BatteryDetails(
            tempL = s16(o + 35) * 0.1, tempR = s16(o + 37) * 0.1,
            voltL = s16(o + 41) * 0.01, voltR = s16(o + 47) * 0.01,
            currentL = s16(o + 43) * -0.1, currentR = s16(o + 49) * -0.1,
        )
    }

    /** A tap on a bud, from message 45 (undocumented; worked out from the logs): byte 0 is the
     *  side (0 left, 1 right), byte 1 the kind – 1, 2, 3 = single, double, triple tap; 4, 5, 7
     *  are the stages of a touch & hold. For taps, byte 11's top bits repeat the count. */
    data class Tap(val left: Boolean, val count: Int)

    fun parseTap(p: ByteArray): Tap? {
        if (p.size < 12) return null
        val kind = p[1].toInt() and 0xFF
        if (kind !in 1..3) return null
        if ((p[11].toInt() and 0xFF) ushr 5 != kind) return null
        return Tap(left = p[0].toInt() == 0, count = kind)
    }

    /** A touch & hold, from message 45: kind 5 comes about half a second after the finger goes
     *  down (kind 4 is only "touched", which also happens when adjusting a bud). Returns the side
     *  (true = left), or null. The buds send this whatever touch & hold is set to. */
    fun parseHold(p: ByteArray): Boolean? {
        if (p.size < 12) return null
        if ((p[1].toInt() and 0xFF) != 5 || (p[11].toInt() and 0xFF) ushr 5 != 4) return null
        return p[0].toInt() == 0
    }
}
