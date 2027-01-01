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

/** What's said in the buds when a call rings: "Call from Mum, on WhatsApp". */
fun callAnnouncement(caller: String?, app: String?): String {
    // any app can post something that looks like a call: don't read out a page of text
    val who = caller?.replace(Regex("\\s+"), " ")?.trim()?.take(60)?.takeIf { it.isNotBlank() }
    val via = if (app == null || app == "Phone") "" else ", on $app"
    return when {
        who == null -> "Incoming call$via"
        isPhoneNumber(who) -> "Unknown caller$via"      // not saved in contacts
        else -> "Call from $who$via"
    }
}

/** A bare phone number (the caller isn't a saved contact). */
fun isPhoneNumber(s: String) = s.count { it.isDigit() } >= 3 && s.all { it.isDigit() || it in "+-() .\u00a0\u202a\u202c" }

/** The caller from a call notification's title / text (some dialers put "Incoming call" in the title). */
fun callerFrom(title: CharSequence?, text: CharSequence?): String? {
    fun generic(s: String) = s.isBlank() || s.contains("incoming", ignoreCase = true) ||
        s.contains("calling", ignoreCase = true) || s.contains("call", ignoreCase = true) && s.split(" ").size <= 3 && s.lowercase().endsWith("call")
    val t = title?.toString()?.trim().orEmpty()
    if (!generic(t)) return t
    val x = text?.toString()?.trim().orEmpty()
    return x.takeIf { !generic(it) }
}
