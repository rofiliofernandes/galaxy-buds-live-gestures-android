package dev.budsgestures

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Path
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent

/**
 * Pauses / plays YouTube Shorts and Instagram Reels with a tap on the buds.
 *
 * A tap on the buds is a play/pause button press, and Android hands it to the app that says it's
 * playing media. Shorts and Reels don't, so the press does nothing there. This accessibility
 * service taps the middle of the screen instead – what you'd do with your finger. It only
 * looks at which app is in front (no screen content) and only taps in those two apps.
 */
class ScreenTapService : AccessibilityService() {

    companion object {
        @Volatile var instance: ScreenTapService? = null
            private set
        val SHORT_VIDEO_APPS = setOf("com.google.android.youtube", "com.instagram.android")
        /** Windows that open on top for a moment and don't mean you've left the app. */
        private val OVERLAYS = listOf("com.android.systemui", "inputmethod", "keyboard")
    }

    @Volatile var front: String? = null
        private set

    override fun onServiceConnected() { instance = this; AppState.detail("Shorts & Reels tapping is on") }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (OVERLAYS.any { pkg.contains(it) }) return
        front = pkg
    }

    override fun onInterrupt() {}

    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    /** YouTube or Instagram, if it's in front and you're looking at it (screen on, unlocked). */
    fun shortVideoAppInFront(): String? {
        val pkg = front ?: return null
        if (pkg !in SHORT_VIDEO_APPS) return null
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val kg = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        return if (pm.isInteractive && !kg.isKeyguardLocked) pkg else null
    }

    /** A short tap in the middle of the screen. */
    fun tapMiddle(): Boolean {
        val m = resources.displayMetrics
        val path = Path().apply { moveTo(m.widthPixels / 2f, m.heightPixels / 2f) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        return dispatchGesture(g, null, null)
    }
}
