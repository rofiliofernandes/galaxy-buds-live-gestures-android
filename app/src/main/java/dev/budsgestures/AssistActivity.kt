package dev.budsgestures

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * Invisible screen that opens the phone's own assistant (Gemini, when it's set as the digital
 * assistant) – the same as long-pressing the side key – then closes.
 *
 * The old way, an ACTION_ASSIST intent, was answered by the Google app's search screen on the S23
 * (23 Dec: looking up opened Google search, while "OK Google" opened Gemini). Activity.showAssist()
 * goes to the assistant the phone is set to, but only works from a screen that's in front – hence
 * this one. If that fails, open the Gemini app itself.
 */
class AssistActivity : Activity() {
    private var asked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(0, 0)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || asked) return
        asked = true
        val how = when {
            runCatching { showAssist(null) }.getOrDefault(false) -> "opened the phone's assistant"
            openGeminiApp() -> "opened the Gemini app (the phone's assistant didn't answer)"
            else -> "couldn't open Gemini – is it installed and set as the digital assistant?"
        }
        AppState.log("Look up → $how")
        if (!how.startsWith("couldn't")) pressMicSoon()
        finish()
        overridePendingTransition(0, 0)
    }

    private fun openGeminiApp(): Boolean {
        val launch = packageManager.getLaunchIntentForPackage(GEMINI) ?: return false
        return runCatching { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    }

    companion object {
        const val GEMINI = "com.google.android.apps.bard"
        private val main = Handler(Looper.getMainLooper())

        /** Gemini opens ready for typing – press its mic so you can just talk (23 Dec). Tries for
         *  a few seconds while Gemini comes up. Needs the accessibility service (Shorts & Reels). */
        fun pressMicSoon(attempt: Int = 0) {
            main.postDelayed({
                val screen = ScreenTapService.instance
                if (screen == null) {
                    AppState.log("Gemini: couldn't press the mic – turn on \"Shorts & Reels\" (Accessibility) for Buds Gestures")
                    return@postDelayed
                }
                val r = screen.pressGeminiMic()
                when {
                    r != null -> AppState.log("Gemini: $r")
                    attempt < 10 -> pressMicSoon(attempt + 1)
                    else -> AppState.log("Gemini: couldn't find the mic button" +
                        screen.lastGeminiLabels.takeIf { it.isNotEmpty() }?.let { " (saw: ${it.joinToString()})" }.orEmpty())
                }
            }, if (attempt == 0) 700L else 300L)
        }
    }
}
