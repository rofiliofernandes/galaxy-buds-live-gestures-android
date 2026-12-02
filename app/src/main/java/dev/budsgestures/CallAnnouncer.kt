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

    // The ringtone is turned down while the caller is announced, so the name is easy to hear.
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
    private var ringVolumeBefore = -1
    private val restoreRing = Runnable { restoreRingtone() }

    private fun lowerRingtone() {
        if (ringVolumeBefore >= 0) return
        try {
            val v = audio.getStreamVolume(android.media.AudioManager.STREAM_RING)
            if (v <= 1) return
            ringVolumeBefore = v
            audio.setStreamVolume(android.media.AudioManager.STREAM_RING, maxOf(1, v / 4), 0)
        } catch (_: Exception) { ringVolumeBefore = -1 }   // e.g. Do Not Disturb: leave it alone
    }

    private fun restoreRingtone() {
        main.removeCallbacks(restoreRing)
        if (ringVolumeBefore < 0) return
        try { audio.setStreamVolume(android.media.AudioManager.STREAM_RING, ringVolumeBefore, 0) } catch (_: Exception) {}
        ringVolumeBefore = -1
    }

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
        lowerRingtone()
        speak(text)
        main.removeCallbacks(repeat)
        main.postDelayed(repeat, 6000)
        main.removeCallbacks(restoreRing)
        main.postDelayed(restoreRing, 10_000)   // after the repeat has been said
    }

    /** Say something once (not repeated). Doesn't interrupt a caller announcement. */
    fun say(text: String) {
        if (lastText != null) return
        AppState.log("Saying: \"$text\"")
        speak(text)
    }

    fun stop() {
        restoreRingtone()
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
