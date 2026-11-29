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

fun keyName(code: Int): String = when (code) {
    DoubleTapDetector.KEYCODE_HEADSETHOOK -> "HEADSETHOOK"
    DoubleTapDetector.KEYCODE_MEDIA_PLAY_PAUSE -> "PLAY_PAUSE"
    DoubleTapDetector.KEYCODE_MEDIA_NEXT -> "NEXT"
    DoubleTapDetector.KEYCODE_MEDIA_PLAY -> "PLAY"
    DoubleTapDetector.KEYCODE_MEDIA_PAUSE -> "PAUSE"
    88 -> "PREVIOUS"
    else -> "key $code"
}

/**
 * Touch & hold ("Other" mode) on the left/right bud:
 *  - both buds held within [bothWindow] seconds -> BOTH (immediately on the second hold)
 *  - otherwise a single hold is reported once [bothWindow] has passed without the other bud.
 */
class HoldCombiner(private val bothWindow: Double = 2.0) {
    enum class Side { LEFT, RIGHT }
    sealed class Result {
        data class Single(val side: Side) : Result()
        object Both : Result()
    }

    private var pendingSide: Side? = null
    private var pendingAt = 0.0

    /** Call on every hold. Returns BOTH right away, or null (then call [due] after [bothWindow]). */
    fun onHold(side: Side, t: Double): Result? {
        val p = pendingSide
        if (p != null && p != side && t - pendingAt <= bothWindow) {
            pendingSide = null
            return Result.Both
        }
        pendingSide = side
        pendingAt = t
        return null
    }

    /** Call [bothWindow] after a hold: returns the single hold if no second bud followed. */
    fun due(t: Double): Result? {
        val p = pendingSide ?: return null
        if (t - pendingAt < bothWindow) return null
        pendingSide = null
        return Result.Single(p)
    }
}
