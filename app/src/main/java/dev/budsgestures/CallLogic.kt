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

/**
 * "Hold twice to hang up":
 *  - first touch & hold  -> ASK (play a beep), wait up to [confirmWindow] seconds
 *  - second touch & hold -> HANG_UP
 *  - holds right around an earbud slipping out / being pushed back in -> IGNORED
 */
class HangupConfirmer(
    private val confirmWindow: Double = 3.0,
    private val wearIgnore: Double = 1.5,
) {
    enum class Result { ASK, HANG_UP, IGNORED }

    private var pendingUntil = Double.NEGATIVE_INFINITY
    private var lastWearChange = Double.NEGATIVE_INFINITY

    fun wearChanged(t: Double) {
        lastWearChange = t
        pendingUntil = Double.NEGATIVE_INFINITY   // adjusting the bud cancels a pending confirm
    }

    fun hold(t: Double): Result {
        if (t - lastWearChange < wearIgnore) return Result.IGNORED
        return if (t <= pendingUntil) {
            pendingUntil = Double.NEGATIVE_INFINITY
            Result.HANG_UP
        } else {
            pendingUntil = t + confirmWindow
            Result.ASK
        }
    }

    fun reset() { pendingUntil = Double.NEGATIVE_INFINITY }
}
