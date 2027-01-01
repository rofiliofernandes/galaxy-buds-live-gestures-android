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

    /** Practice mode: pretend a call is ringing / in progress until [practiceUntil] (elapsedRealtime ms). */
    @Volatile var practiceState: CallState? = null
    @Volatile var practiceUntil = 0L

    /** The call state gestures should use: a practice call if one is running, otherwise the real one. */
    fun gestureCallState(): CallState {
        val p = practiceState
        if (p != null && android.os.SystemClock.elapsedRealtime() < practiceUntil) return p
        practiceState = null
        return callState
    }

    val practising get() = practiceState != null && android.os.SystemClock.elapsedRealtime() < practiceUntil
    @Volatile var samplesPerSec = 0.0
    @Volatile var nodDev = 0.0
    @Volatile var shakeDev = 0.0
    @Volatile var serviceRunning = false
    /** Home screen open: refresh voltage & temperature more often. */
    @Volatile var homeVisible = false
    /** The Head gestures page (with its Live readout) is open. */
    @Volatile var gesturesPageVisible = false
    /** null = unknown (buds not connected yet) */
    @Volatile var touchLocked: Boolean? = null
    @Volatile var holdIsOther: Boolean? = null

    // ---------------------------------------------------------------- log
    // Entries are kept in memory and saved to a file, so they survive disconnects,
    // stopping the service and app restarts.

    class Entry(val time: Long, val detail: Boolean, val msg: String)

    private const val MAX_ENTRIES = 2000
    private val entries = ArrayDeque<Entry>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    @Volatile private var logFile: java.io.File? = null

    /** Loads the saved log once (call from activity/service onCreate). */
    fun init(ctx: Context) {
        BatteryHistory.init(ctx.filesDir)
        if (logFile != null) return
        val f = java.io.File(ctx.filesDir, "activity.log")
        logFile = f
        try {
            if (f.exists()) synchronized(entries) {
                f.readLines().takeLast(MAX_ENTRIES).forEach { line ->
                    val parts = line.split('\t', limit = 3)
                    if (parts.size == 3) entries.addLast(Entry(parts[0].toLongOrNull() ?: 0L, parts[1] == "D", parts[2]))
                }
            }
        } catch (_: Exception) {}
    }

    /** Important events, shown on the main screen. */
    fun log(msg: String) = add(false, msg)

    /** Extra details, shown only on the full log page. */
    fun detail(msg: String) = add(true, msg)

    private fun add(detail: Boolean, msg: String) {
        val e = Entry(System.currentTimeMillis(), detail, msg.replace('\n', ' ').replace('\t', ' '))
        val trim: Boolean
        synchronized(entries) {
            entries.addLast(e)
            trim = entries.size > MAX_ENTRIES
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
        }
        val f = logFile
        if (f != null) writer.execute {
            try {
                if (trim) f.writeText(synchronized(entries) { entries.joinToString("") { line(it) } })
                else f.appendText(line(e))
            } catch (_: Exception) {}
        }
        changed()
    }

    private fun line(e: Entry) = "${e.time}\t${if (e.detail) "D" else "I"}\t${e.msg}\n"

    /** Newest first. */
    fun logLines(includeDetails: Boolean, limit: Int = Int.MAX_VALUE, fullDate: Boolean = false): List<String> =
        synchronized(entries) {
            entries.asReversed().asSequence()
                .filter { includeDetails || !it.detail }
                .take(limit)
                .map { (if (fullDate) dateFmt else timeFmt).format(Date(it.time)) + (if (it.detail) "  · " else "  ") + it.msg }
                .toList()
        }

    fun logText(): String = logLines(false).joinToString("\n")

    fun clearLog() {
        synchronized(entries) { entries.clear() }
        logFile?.let { f -> writer.execute { try { f.writeText("") } catch (_: Exception) {} } }
        changed()
    }

    fun changed() = main.post { listeners.forEach { it() } }
    fun addListener(l: () -> Unit) = listeners.add(l)

    fun removeListener(l: () -> Unit) = listeners.remove(l)
}

/** User settings. */
class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Only list gestures in the log. Off unless you turn it on, so a nod really answers from the start. */
    var testMode: Boolean
        get() = p.getBoolean("testMode", false)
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
        get() = p.getBoolean("holdDeclines2", false)     // off: touch & hold stays for volume
        set(v) = p.edit().putBoolean("holdDeclines2", v).apply()

    /** Last case battery reading for a pair, and when (the case only reports with a bud inside). */
    fun lastCase(device: String): Pair<Int, Long>? = p.getString("case_$device", null)?.split(",")
        ?.let { (v, t) -> v.toIntOrNull()?.let { it to (t.toLongOrNull() ?: 0L) } }

    fun setLastCase(device: String, value: Int, at: Long) = p.edit().putString("case_$device", "$value,$at").apply()

    /** Double tap during a call (WhatsApp or phone) ends it. */
    var doubleTapEnds: Boolean
        get() = p.getBoolean("doubleTapEnds", true)
        set(v) = p.edit().putBoolean("doubleTapEnds", v).apply()

    /** Touch & hold options to put back after a call ("left,right"), or null. */
    var touchToRestore: String?     // per pair, like everything about the buds themselves
        get() = p.getString("touchToRestore_${AppState.deviceName}", null)
        set(v) = p.edit().putString("touchToRestore_${AppState.deviceName}", v).apply()

    /** When this pair was last connected (ms since 1970), or null if it isn't known. */
    fun lastConnected(pair: String): Long? =
        p.getLong("lastConnectedAt", 0L).takeIf { it > 0 && (pair.isEmpty() || p.getString("lastConnectedPair", "") == pair) }
    fun connectedNow(pair: String) = p.edit().putLong("lastConnectedAt", System.currentTimeMillis()).putString("lastConnectedPair", pair).apply()

    /** The touch lock left on by an older version has been taken off. */
    var unlockedOnce: Boolean
        get() = p.getBoolean("unlockedOnce", false)
        set(v) = p.edit().putBoolean("unlockedOnce", v).apply()

    /** The touch & hold options chosen in this app for a pair ("left,right"), put back
     *  whenever that pair connects (a call could leave them on "Other"). */
    fun touchPref(device: String): Pair<Int, Int>? = p.getString("touchPref_$device", null)?.split(",")
        ?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    fun setTouchPref(device: String, left: Int, right: Int) = p.edit().putString("touchPref_$device", "$left,$right").apply()

    /** Say "Music paused" / "Music started" in the buds. */
    var sayMusic: Boolean
        get() = p.getBoolean("sayMusic", true)
        set(v) = p.edit().putBoolean("sayMusic", v).apply()

    /** Say who's calling in the buds when a call rings. */
    var announceCalls: Boolean
        get() = p.getBoolean("announceCalls", true)
        set(v) = p.edit().putBoolean("announceCalls", v).apply()

    /** How fast touch & hold "Volume" changes the volume: 0 slow (half), 1 normal (the buds'
     *  own speed), 2 fast (double), 3 very fast (triple). */
    var holdVolumeSpeed: Int
        get() = p.getInt("holdVolumeSpeed", 1)
        set(v) = p.edit().putInt("holdVolumeSpeed", v.coerceIn(0, 3)).apply()

    /** Say when a bud in your ear drops to this battery % (0 = off). */
    var lowBatteryWarn: Int
        get() = p.getInt("lowBatteryWarn", 30)
        set(v) = p.edit().putInt("lowBatteryWarn", v).apply()

    var leftHold: HoldAction
        get() = HoldAction.from(p.getString("leftHold", null), HoldAction.VOLUME_DOWN)
        set(v) = p.edit().putString("leftHold", v.name).apply()

    var rightHold: HoldAction
        get() = HoldAction.from(p.getString("rightHold", null), HoldAction.VOLUME_UP)
        set(v) = p.edit().putString("rightHold", v.name).apply()

    /** Start automatically when Galaxy Buds connect over Bluetooth, stop after they disconnect. */
    /** Keep the service waiting after the buds disconnect, so it reconnects by itself (realme
     *  doesn't always deliver the "buds connected" signal to an app that has stopped). */
    var stayReady: Boolean
        get() = p.getBoolean("stayReady", true)
        set(v) = p.edit().putBoolean("stayReady", v).apply()

    /** You pressed Stop: don't start again by yourself until the buds disconnect and reconnect, or you press Start. */
    var userStopped: Boolean
        get() = p.getBoolean("userStopped", false)
        set(v) = p.edit().putBoolean("userStopped", v).apply()

    var autoConnect: Boolean
        get() = p.getBoolean("autoConnect", true)
        set(v) = p.edit().putBoolean("autoConnect", v).apply()

    /** iPhone-style pop-up with battery when the buds connect. */
    var connectPopup: Boolean
        get() = p.getBoolean("connectPopup", true)
        set(v) = p.edit().putBoolean("connectPopup", v).apply()

    var startOnBoot: Boolean
        get() = p.getBoolean("startOnBoot", false)
        set(v) = p.edit().putBoolean("startOnBoot", v).apply()

    /** Starting music takes two nods (no accidental starts) rather than one. */
    var nodTwice: Boolean
        get() = p.getBoolean("nodTwice", true)
        set(v) = p.edit().putBoolean("nodTwice", v).apply()

    /** Pausing music: one shake (true) or two. */
    var singleMusic: Boolean
        get() = p.getBoolean("singleMusic", true)
        set(v) = p.edit().putBoolean("singleMusic", v).apply()

    /** Pause what's playing after your head has hardly moved for this many minutes (0 = off). */
    var sleepPauseMinutes: Int
        get() = p.getInt("sleepPauseMinutes", 15)
        set(v) = p.edit().putInt("sleepPauseMinutes", v).apply()

    /** Pause music when both buds come out of your ears. */
    var pauseOnRemove: Boolean
        get() = p.getBoolean("pauseOnRemove", true)
        set(v) = p.edit().putBoolean("pauseOnRemove", v).apply()

    /** Resume it when you put a bud back in (only what this app paused). */
    var resumeOnWear: Boolean
        get() = p.getBoolean("resumeOnWear", true)
        set(v) = p.edit().putBoolean("resumeOnWear", v).apply()

    /** Master switch for head gestures (quick settings). */
    var gesturesOn: Boolean
        get() = p.getBoolean("gesturesOn", true)
        set(v) = p.edit().putBoolean("gesturesOn", v).apply()

    /** Connect pop-up at the top of the screen instead of the bottom. */
    var popupTop: Boolean
        get() = p.getBoolean("popupTop", false)
        set(v) = p.edit().putBoolean("popupTop", v).apply()

    /** Connect pop-up's card: 0 = see-through grey, 1 = solid black, 2 = none, only the buds and numbers. */
    var popupBackground: Int
        get() = p.getInt("popupBackground", 0).coerceIn(0, 2)
        set(v) = p.edit().putInt("popupBackground", v).apply()

    /** Calibrated head axes (turn left, nod down, tilt left – earbud frame) for one pair of buds. */
    fun headAxes(device: String): Triple<DoubleArray, DoubleArray, DoubleArray>? {
        val v = p.getString("axes_$device", null)?.split(",")?.mapNotNull { it.toDoubleOrNull() } ?: return null
        if (v.size != 9) return null
        return Triple(doubleArrayOf(v[0], v[1], v[2]), doubleArrayOf(v[3], v[4], v[5]), doubleArrayOf(v[6], v[7], v[8]))
    }

    /** "Up" in the earbud's frame with the head upright, recorded during calibration. */
    fun upright(device: String): DoubleArray? =
        p.getString("upright_$device", null)?.split(",")?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 3 }?.toDoubleArray()

    fun setUpright(device: String, up: DoubleArray?) {
        if (up == null) p.edit().remove("upright_$device").apply()
        else p.edit().putString("upright_$device", up.joinToString(",")).apply()
    }

    fun setHeadAxes(device: String, axes: Triple<DoubleArray, DoubleArray, DoubleArray>?) {
        if (axes == null) p.edit().remove("axes_$device").remove("upright_$device").apply()
        else p.edit().putString("axes_$device", (axes.first + axes.second + axes.third).joinToString(",")).apply()
    }

    /** 0 = less sensitive, 1 = normal, 2 = more sensitive */
    var sensitivity: Int
        get() = p.getInt("sensitivity", 1)
        set(v) = p.edit().putInt("sensitivity", v).apply()

    /** Nod and shake sensitivity, 0 (least) … 4 (most); until set, taken from the old single setting. */
    var nodLevel: Int
        get() = p.getInt("nodLevel", sensitivity + 1)
        set(v) = p.edit().putInt("nodLevel", v.coerceIn(0, 4)).apply()
    var shakeLevel: Int
        get() = p.getInt("shakeLevel", sensitivity + 1)
        set(v) = p.edit().putInt("shakeLevel", v.coerceIn(0, 4)).apply()

    /** How far (rad) a nod / shake must move, least → most sensitive. */
    fun thresholds(): Pair<Double, Double> = NOD_LEVELS[nodLevel.coerceIn(0, 4)] to SHAKE_LEVELS[shakeLevel.coerceIn(0, 4)]

    companion object {
        val LEVEL_NAMES = listOf("Least", "Less", "Normal", "More", "Most")
        val NOD_LEVELS = listOf(0.32, 0.25, 0.18, 0.15, 0.13)
        val SHAKE_LEVELS = listOf(0.65, 0.50, 0.35, 0.30, 0.25)
        /** Quick swings in a row that make a shake (4 = left-right-left and back). */
        val SHAKE_SWINGS = listOf(5, 4, 4, 4, 3)
        val SHAKE_HELP = listOf("a big shake, left and right twice", "a big, quick left-right-left", "a quick left-right-left",
            "a smaller left-right-left", "even a short left-right – may pause by accident")
        val NOD_HELP = listOf("a deep nod", "a clear nod", "a normal nod", "a small nod", "a tiny nod – may count by accident")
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
