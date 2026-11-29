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

    // SPATIAL_AUDIO_CONTROL payloads
    const val SPATIAL_ATTACH = 0
    const val SPATIAL_DETACH = 1
    const val SPATIAL_KEEPALIVE = 4

    // SPATIAL_AUDIO_DATA event ids
    const val DATA_GRV = 32      // head orientation quaternion
    const val DATA_WEAR_ON = 33
    const val DATA_WEAR_OFF = 34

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
}
