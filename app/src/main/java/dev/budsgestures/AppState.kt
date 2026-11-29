package dev.budsgestures

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** Shared state between the service and the screen (same process). */
object AppState {
    @Volatile var connection = "Not running"
    @Volatile var deviceName = ""
    @Volatile var battery = ""
    @Volatile var callState = CallState.IDLE
    @Volatile var callApp: String? = null
    @Volatile var samplesPerSec = 0.0
    @Volatile var nodDev = 0.0
    @Volatile var shakeDev = 0.0
    @Volatile var tiltDev = 0.0
    @Volatile var serviceRunning = false
    /** null = unknown (buds not connected yet) */
    @Volatile var touchLocked: Boolean? = null
    @Volatile var holdIsOther: Boolean? = null

    private val log = ArrayDeque<String>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(msg: String) {
        synchronized(log) {
            log.addFirst("${fmt.format(Date())}  $msg")
            while (log.size > 40) log.removeLast()
        }
        changed()
    }

    fun logText(): String = synchronized(log) { log.joinToString("\n") }

    fun changed() = main.post { listeners.forEach { it() } }
    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
}

/** User settings. */
class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var testMode: Boolean
        get() = p.getBoolean("testMode", true)
        set(v) = p.edit().putBoolean("testMode", v).apply()

    var mediaGestures: Boolean
        get() = p.getBoolean("mediaGestures", true)
        set(v) = p.edit().putBoolean("mediaGestures", v).apply()

    var callGestures: Boolean
        get() = p.getBoolean("callGestures", true)
        set(v) = p.edit().putBoolean("callGestures", v).apply()

    /** Double tap answers / ends WhatsApp & other app calls (caught as media buttons). */
    var tapControls: Boolean
        get() = p.getBoolean("tapControls", true)
        set(v) = p.edit().putBoolean("tapControls", v).apply()

    /** Touch & hold ("Other" mode) declines a ringing WhatsApp / app call. */
    var holdDeclines: Boolean
        get() = p.getBoolean("holdDeclines", true)
        set(v) = p.edit().putBoolean("holdDeclines", v).apply()

    /** In a call: tilt head left (hold) -> beep -> nod = hang up */
    var tiltHangUp: Boolean
        get() = p.getBoolean("tiltHangUp", true)
        set(v) = p.edit().putBoolean("tiltHangUp", v).apply()

    var bothHoldLocks: Boolean
        get() = p.getBoolean("bothHoldLocks", true)
        set(v) = p.edit().putBoolean("bothHoldLocks", v).apply()

    var leftHold: HoldAction
        get() = HoldAction.from(p.getString("leftHold", null), HoldAction.VOLUME_DOWN)
        set(v) = p.edit().putString("leftHold", v.name).apply()

    var rightHold: HoldAction
        get() = HoldAction.from(p.getString("rightHold", null), HoldAction.VOLUME_UP)
        set(v) = p.edit().putString("rightHold", v.name).apply()

    var startOnBoot: Boolean
        get() = p.getBoolean("startOnBoot", false)
        set(v) = p.edit().putBoolean("startOnBoot", v).apply()

    /** 0 = less sensitive, 1 = normal, 2 = more sensitive */
    var sensitivity: Int
        get() = p.getInt("sensitivity", 1)
        set(v) = p.edit().putInt("sensitivity", v).apply()

    fun thresholds(): Pair<Double, Double> = when (sensitivity) {
        0 -> 0.25 to 0.50
        2 -> 0.13 to 0.25
        else -> 0.18 to 0.35
    }
}

/** What a single touch & hold does (buds in "Other" mode). */
enum class HoldAction(val label: String) {
    VOLUME_DOWN("Volume down"),
    VOLUME_UP("Volume up"),
    PLAY_PAUSE("Play / pause"),
    ASSISTANT("Assistant"),
    NONE("Nothing");

    companion object {
        fun from(name: String?, default: HoldAction) = entries.firstOrNull { it.name == name } ?: default
    }
}
