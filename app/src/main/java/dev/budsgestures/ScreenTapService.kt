package dev.budsgestures

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Path
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Pauses / plays YouTube Shorts and Instagram Reels with a tap on the buds.
 *
 * A tap on the buds is a play/pause button press, and Android hands it to the app that says it's
 * playing media. Shorts and Reels don't, so the press does nothing there. This accessibility
 * service taps the middle of the screen instead – what you'd do with your finger. It only
 * looks at which app is in front and only taps in those two apps.
 *
 * It also presses Gemini's microphone button after the look-up gesture opens Gemini (Gemini opens
 * ready for typing, 23 Dec). For that it reads the buttons in Gemini's own window – nothing else.
 */
class ScreenTapService : AccessibilityService() {

    companion object {
        @Volatile var instance: ScreenTapService? = null
            private set
        val SHORT_VIDEO_APPS = setOf("com.google.android.youtube", "com.instagram.android")
        /** Windows that open on top for a moment and don't mean you've left the app. */
        private val OVERLAYS = listOf("com.android.systemui", "inputmethod", "keyboard")
        /** Gemini's windows: the app and the overlay (run by the Google app). */
        private val GEMINI = setOf("com.google.android.apps.bard", "com.google.android.googlequicksearchbox")
        private val MIC_WORDS = listOf("microphone", "mic", "speak", "voice", "talk")
        private val LISTENING_WORDS = listOf("listening", "stop")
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

    /**
     * Press the microphone button in Gemini. Returns what happened, or null if Gemini or its mic
     * button isn't showing yet (try again a moment later). Leaves it alone if it's already
     * listening – pressing it then would stop it.
     */
    fun pressGeminiMic(): String? {
        val roots = try { windows.mapNotNull { it.root } } catch (_: Exception) { emptyList() }
            .ifEmpty { listOfNotNull(rootInActiveWindow) }
        val gemini = roots.filter { it.packageName?.toString() in GEMINI }
        if (gemini.isEmpty()) return null
        val nodes = gemini.flatMap { all(it) }
        fun label(n: AccessibilityNodeInfo) = (n.contentDescription ?: n.text ?: "").toString()
        if (nodes.any { n -> label(n).lowercase().let { l -> LISTENING_WORDS.any { l.contains(it) } } })
            return "Gemini is already listening"
        for (word in MIC_WORDS) {
            val n = nodes.firstOrNull { label(it).lowercase().contains(word) } ?: continue
            var c: AccessibilityNodeInfo? = n
            while (c != null && !c.isClickable) c = c.parent
            if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "pressed Gemini's \"${label(n)}\" button"
        }
        lastGeminiLabels = nodes.map { label(it) }.filter { it.isNotBlank() }.distinct().take(12)
        return null
    }

    /** Button labels seen in Gemini the last time no mic button was found (for the log). */
    var lastGeminiLabels: List<String> = emptyList()
        private set

    private fun all(n: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(); val stack = ArrayDeque(listOf(n))
        while (stack.isNotEmpty() && out.size < 400) {
            val x = stack.removeLast(); out += x
            for (i in 0 until x.childCount) x.getChild(i)?.let { stack.addLast(it) }
        }
        return out
    }

    /** A short tap in the middle of the screen. */
    fun tapMiddle(): Boolean {
        val m = resources.displayMetrics
        val path = Path().apply { moveTo(m.widthPixels / 2f, m.heightPixels / 2f) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        return dispatchGesture(g, null, null)
    }
}
