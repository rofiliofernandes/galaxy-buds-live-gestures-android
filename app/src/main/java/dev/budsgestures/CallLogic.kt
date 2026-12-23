package dev.budsgestures

/** Pure-Kotlin call helpers (unit-tested on the JVM). */

enum class CallState { IDLE, RINGING, IN_CALL }

enum class CallButton { ANSWER, DECLINE, HANG_UP, OTHER }

/** Classifies a call notification's button by its label (English labels). */
fun classifyCallButton(label: CharSequence?): CallButton {
    val s = label?.toString()?.lowercase()?.trim() ?: return CallButton.OTHER
    return when {
        s.contains("answer") || s.contains("accept") || s == "pick up" -> CallButton.ANSWER
        s.contains("decline") || s.contains("reject") || s.contains("ignore") -> CallButton.DECLINE
        s.contains("hang up") || s.contains("hangup") || s.contains("end call") ||
            s == "end" || s.contains("leave call") || s.contains("disconnect") -> CallButton.HANG_UP
        else -> CallButton.OTHER
    }
}

/** True for the phone's own calling apps (their calls already work with the Buds' controls). */
fun isPhoneApp(pkg: String?): Boolean {
    val p = pkg ?: return false
    return p.contains("incallui") || p.contains("dialer") || p.contains("telecom") ||
        p == "com.android.phone" || p.contains("samsung.android.app.telephonyui")
}

/**
 * Turns earbud button presses that reach the phone as media keys into a "double tap".
 * Depending on the Buds' firmware, a double tap may arrive as one NEXT key, one
 * HEADSETHOOK key, or two PLAY/PAUSE keys close together.
 */
class DoubleTapDetector(private val maxGap: Double = 0.7) {
    private var lastSingle = Double.NEGATIVE_INFINITY

    /** Returns true when the key press completes a double tap. */
    fun onKey(t: Double, keyCode: Int): Boolean = when (keyCode) {
        KEYCODE_MEDIA_NEXT, KEYCODE_HEADSETHOOK -> { lastSingle = Double.NEGATIVE_INFINITY; true }
        KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_MEDIA_PLAY, KEYCODE_MEDIA_PAUSE -> {
            if (t - lastSingle <= maxGap) { lastSingle = Double.NEGATIVE_INFINITY; true }
            else { lastSingle = t; false }
        }
        else -> false
    }

    companion object {
        // Same values as android.view.KeyEvent (kept as constants so this class runs on a plain JVM)
        const val KEYCODE_HEADSETHOOK = 79
        const val KEYCODE_MEDIA_PLAY_PAUSE = 85
        const val KEYCODE_MEDIA_NEXT = 87
        const val KEYCODE_MEDIA_PLAY = 126
        const val KEYCODE_MEDIA_PAUSE = 127
    }
}

/**
 * A double tap the buds didn't recognise. In real calls (23 Dec) they reported a slightly slow or
 * firm double tap as two separate touches: a tap (kind 1) and a "touched" (kind 4), 0.5–1.1 s
 * apart, in either order. So two touches on one bud close together count, if at least one is a tap.
 * A touch can also be the start of a hold (kind 5 follows, up to ~1 s later), so a pair that ends
 * in a touch only counts once [HOLD_WAIT] has passed without one.
 */
class SlowDoubleTap {
    enum class Result { NO, YES, WAIT }
    private var last = Double.NEGATIVE_INFINITY
    private var lastLeft = false
    private var lastKind = 0

    fun onTouch(t: Double, left: Boolean, kind: Int): Result {
        if (kind != 1 && kind != 4) { reset(); return Result.NO }   // a real double tap, or a hold
        val pair = t - last <= MAX_GAP && left == lastLeft && (kind == 1 || lastKind == 1)
        if (pair) { reset(); return if (kind == 1) Result.YES else Result.WAIT }
        last = t; lastLeft = left; lastKind = kind
        return Result.NO
    }

    fun reset() { last = Double.NEGATIVE_INFINITY }

    companion object {
        const val MAX_GAP = 1.3     // s between the two touches
        const val HOLD_WAIT = 1.2   // s
    }
}

fun keyName(code: Int): String = when (code) {
    DoubleTapDetector.KEYCODE_HEADSETHOOK -> "HEADSETHOOK"
    DoubleTapDetector.KEYCODE_MEDIA_PLAY_PAUSE -> "PLAY_PAUSE"
    DoubleTapDetector.KEYCODE_MEDIA_NEXT -> "NEXT"
    DoubleTapDetector.KEYCODE_MEDIA_PLAY -> "PLAY"
    DoubleTapDetector.KEYCODE_MEDIA_PAUSE -> "PAUSE"
    88 -> "PREVIOUS"
    else -> "key $code"
}
