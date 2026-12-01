package dev.budsgestures

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Says who is calling ("Call from Mum, on WhatsApp") in the buds when a call starts ringing,
 * and once more a few seconds later if it's still ringing. Uses the phone's own text-to-speech.
 */
class CallAnnouncer(ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var ready = false
    private var pending: String? = null
    private val tts: TextToSpeech = TextToSpeech(ctx.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (!ready) AppState.log("Can't announce callers – the phone's text-to-speech isn't available")
        else pending?.let { pending = null; speak(it) }
    }

    init {
        tts.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build())
    }

    private val repeat = Runnable { lastText?.let { speak(it) } }
    private var lastText: String? = null

    fun announce(caller: String?, app: String?) {
        val who = caller?.takeIf { it.isNotBlank() }
        val via = if (app == null || app == "Phone") "" else ", on $app"
        val text = when {
            who == null -> "Incoming call$via"
            isNumber(who) -> "Unknown caller$via"      // not saved in contacts
            else -> "Call from $who$via"
        }
        lastText = text
        AppState.log("Announcing: \"$text\"")
        speak(text)
        main.removeCallbacks(repeat)
        main.postDelayed(repeat, 6000)
    }

    /** Say something once (not repeated). Doesn't interrupt a caller announcement. */
    fun say(text: String) {
        if (lastText != null) return
        AppState.log("Saying: \"$text\"")
        speak(text)
    }

    fun stop() {
        lastText = null
        main.removeCallbacks(repeat)
        pending = null
        if (ready) tts.stop()
    }

    private fun speak(text: String) {
        if (!ready) { pending = text; return }
        if (tts.voice == null) tts.language = Locale.getDefault()
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "call")
    }

    fun release() { stop(); tts.shutdown() }

    companion object {
        /** A bare phone number (the caller isn't a saved contact). */
        fun isNumber(s: String) = s.count { it.isDigit() } >= 3 && s.all { it.isDigit() || it in "+-() .\u00a0\u202a\u202c" }

        /** The caller from a call notification's title / text (some dialers put "Incoming call" in the title). */
        fun callerFrom(title: CharSequence?, text: CharSequence?): String? {
            fun generic(s: String) = s.isBlank() || s.contains("incoming", ignoreCase = true) ||
                s.contains("calling", ignoreCase = true) || s.contains("call", ignoreCase = true) && s.split(" ").size <= 3 && s.lowercase().endsWith("call")
            val t = title?.toString()?.trim().orEmpty()
            if (!generic(t)) return t
            val x = text?.toString()?.trim().orEmpty()
            return x.takeIf { !generic(it) }
        }
    }
}
