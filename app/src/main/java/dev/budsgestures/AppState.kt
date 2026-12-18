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
    @Volatile var tiltDev = 0.0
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
        get() = p.getBoolean("holdDeclines2", false)     // off: touch & hold stays for volume
        set(v) = p.edit().putBoolean("holdDeclines2", v).apply()

    /** In a call: tilt head left (hold) -> beep -> nod = hang up */
    /** Last case battery reading for a pair, and when (the case only reports with a bud inside). */
    fun lastCase(device: String): Pair<Int, Long>? = p.getString("case_$device", null)?.split(",")
        ?.let { (v, t) -> v.toIntOrNull()?.let { it to (t.toLongOrNull() ?: 0L) } }

    fun setLastCase(device: String, value: Int, at: Long) = p.edit().putString("case_$device", "$value,$at").apply()

    /** Say in the buds when head gestures stop / start working again. */
    var speakStatus: Boolean
        get() = p.getBoolean("speakStatus", true)
        set(v) = p.edit().putBoolean("speakStatus", v).apply()

    /** During calls, switch touch & hold to "Other" so holding ends (or declines) the call. */
    /** Double tap during a call (WhatsApp or phone) ends it. */
    var doubleTapEnds: Boolean
        get() = p.getBoolean("doubleTapEnds", true)
        set(v) = p.edit().putBoolean("doubleTapEnds", v).apply()

    var holdEndsCalls: Boolean
        get() = p.getBoolean("holdEndsCalls2", false)    // off: double tap ends calls, hold stays for volume
        set(v) = p.edit().putBoolean("holdEndsCalls2", v).apply()

    /** Touch & hold options to put back after a call ("left,right"), or null. */
    var touchToRestore: String?     // per pair, like everything about the buds themselves
        get() = p.getString("touchToRestore_${AppState.deviceName}", null)
        set(v) = p.edit().putString("touchToRestore_${AppState.deviceName}", v).apply()

    /** The touch & hold options chosen in this app for a pair ("left,right"), put back
     *  whenever that pair connects (a call could leave them on "Other"). */
    fun touchPref(device: String): Pair<Int, Int>? = p.getString("touchPref_$device", null)?.split(",")
        ?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    fun setTouchPref(device: String, left: Int, right: Int) = p.edit().putString("touchPref_$device", "$left,$right").apply()

    /** Say who's calling in the buds when a call rings. */
    var announceCalls: Boolean
        get() = p.getBoolean("announceCalls", true)
        set(v) = p.edit().putBoolean("announceCalls", v).apply()

    /** Hang-up countdown beep: 0 normal, 1 loud (longer double pips), 2 very loud (also turns
     *  the call volume to full for each beep). */
    var countdownLoudness: Int
        get() = p.getInt("countdownLoudness", 1)
        set(v) = p.edit().putInt("countdownLoudness", v.coerceIn(0, 2)).apply()

    /** How fast touch & hold "Volume" changes the volume: 0 slow (half), 1 normal (the buds'
     *  own speed), 2 fast (double), 3 very fast (triple). */
    var holdVolumeSpeed: Int
        get() = p.getInt("holdVolumeSpeed", 1)
        set(v) = p.edit().putInt("holdVolumeSpeed", v.coerceIn(0, 3)).apply()

    /** Say when a bud in your ear drops to this battery % (0 = off). */
    var lowBatteryWarn: Int
        get() = p.getInt("lowBatteryWarn", 30)
        set(v) = p.edit().putInt("lowBatteryWarn", v).apply()

    /** Look up and hold for a second to start Gemini (keeps head tracking on while worn). */
    var lookUpAssistant: Boolean
        get() = p.getBoolean("lookUpAssistant", false)
        set(v) = p.edit().putBoolean("lookUpAssistant", v).apply()

    var tiltHangUp: Boolean
        get() = p.getBoolean("tiltHangUp", true)
        set(v) = p.edit().putBoolean("tiltHangUp", v).apply()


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

    /** Seconds the head must stay tilted to hang up (1–3). */
    var hangUpSeconds: Int
        get() = p.getInt("hangUpSeconds3", 3)
        set(v) = p.edit().putInt("hangUpSeconds3", v.coerceIn(1, 5)).apply()

    /** Music: one nod / shake (true, easier on the neck) or two (fewer accidents). */
    var singleMusic: Boolean
        get() = p.getBoolean("singleMusic", true)
        set(v) = p.edit().putBoolean("singleMusic", v).apply()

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
