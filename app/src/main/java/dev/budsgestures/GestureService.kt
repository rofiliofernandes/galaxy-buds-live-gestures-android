package dev.budsgestures

import kotlin.math.sqrt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent

/**
 * Foreground service: keeps the Buds connection and acts on gestures.
 *
 *  Ringing call : nod once = answer, shake once = decline,
 *                 double tap = answer, touch & hold ("Other" mode) = decline   (for app calls like WhatsApp)
 *  In a call    : double tap = end call (app calls); head gestures do nothing
 *  Music        : nod once = play, shake once = pause (or twice each, in settings)
 *
 * Calls from the phone app itself already work with the Buds' built-in controls,
 * so the tap catching is only switched on for calls from other apps.
 */
class GestureService : Service(), BudsLink.Listener {

    companion object {
        private const val CHANNEL = "buds_gestures"
        private const val NOTIF_ID = 1
        private const val WEAR_IGNORE_S = 1.5
        const val ACTION_TOGGLE_LOCK = "dev.budsgestures.TOGGLE_LOCK"
        @Volatile var instance: GestureService? = null
            private set

        fun start(ctx: Context) = ctx.startForegroundService(Intent(ctx, GestureService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, GestureService::class.java))
    }

    private lateinit var settings: Settings
    lateinit var link: BudsLink
        private set
    private val main = Handler(Looper.getMainLooper())
    private val detector = GestureDetector()
    private val doubleTap = DoubleTapDetector()
    private var tone: ToneGenerator? = null
    private var session: MediaSession? = null
    private var silence: AudioTrack? = null
    private var lastUiMs = 0L
    @Volatile private var lastWearChange = Double.NEGATIVE_INFINITY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppState.init(this)
        instance = this
        settings = Settings(this)
        createChannel()
        val pf = android.content.IntentFilter(android.telephony.TelephonyManager.ACTION_PHONE_STATE_CHANGED)
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(phoneStateReceiver, pf, Context.RECEIVER_EXPORTED)
        else registerReceiver(phoneStateReceiver, pf)
        val vf = android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(volumeReceiver, vf, Context.RECEIVER_EXPORTED)
        else registerReceiver(volumeReceiver, vf)
        startForeground(NOTIF_ID, buildNotification("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        applySettings()
        link = BudsLink(this, this)
        link.start()
        AppState.serviceRunning = true
        BudsConnectReceiver.clearAskToStart(this)
        AppState.addListener(widgetUpdater)
        AppState.log("Gesture service started")
        AppState.detail("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), app ${
            try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "?" } }")
        onCallChanged(AppState.callState, AppState.callApp)
        main.postDelayed(healthCheck, 10_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TOGGLE_LOCK) toggleTouchpadLock()
        return START_STICKY
    }

    override fun onDestroy() {
        try { unregisterReceiver(volumeReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(phoneStateReceiver) } catch (_: Exception) {}
        link.stop()
        stopTapCatcher()
        tone?.release()
        announcer?.release()
        AppState.removeListener(widgetUpdater)
        main.removeCallbacks(stopIfStillDisconnected)
        main.removeCallbacks(healthCheck)
        instance = null
        AppState.serviceRunning = false
        AppState.connection = "Not running"
        AppState.log("Gesture service stopped")
        BatteryWidget.update(this, force = true)
        super.onDestroy()
    }

    private var budsReady = false

    /** Keeps the widget current, and shows the connect pop-up once battery levels arrive. */
    private val widgetUpdater: () -> Unit = {
        BatteryWidget.update(this)
        val ready = Buds.connected && Buds.batteryL >= 0
        if (ready && !budsReady && settings.connectPopup) ConnectPopup.show(this)
        if (ready != budsReady) { wasWorn = null; pausedApps = emptyList(); main.removeCallbacks(wearCheck); if (ready) main.postDelayed(wearCheck, 1500) }
        budsReady = ready
    }

    private val stopIfStillDisconnected = Runnable {
        if (!Buds.connected && settings.autoConnect) {
            if (settings.stayReady) {
                AppState.log("Buds disconnected – waiting for them to reconnect")
                updateNotification("Waiting for your buds to connect")
            } else {
                AppState.log("Buds disconnected – the app will start again when they reconnect")
                stopSelf()
            }
        }
    }

    /** Called when Galaxy Buds drop their Bluetooth connection: stop after 20 s unless they come back. */
    fun onBudsBluetoothDisconnected(name: String) {
        AppState.detail("$name disconnected over Bluetooth")
        main.removeCallbacks(stopIfStillDisconnected)
        main.postDelayed(stopIfStillDisconnected, 20_000)
    }

    enum class PracticeEvent { ANSWERED, DECLINED, TICK, CANCELLED, HUNG_UP }

    /** Set by the practice call screen to follow what the gestures did. */
    var practiceListener: ((PracticeEvent, Int) -> Unit)? = null

    /** Pretend a call is ringing or in progress so the gestures can be tried safely. */
    fun startPractice(state: CallState, seconds: Int = 120) {
        AppState.practiceState = state
        updateSensor()
        AppState.practiceUntil = SystemClock.elapsedRealtime() + seconds * 1000L
        AppState.log(if (state == CallState.RINGING) "Practice: call ringing – nod once to answer or shake once to decline"
                     else "Practice: in a call – tilt your head left and hold for ${settings.hangUpSeconds} s")
        main.removeCallbacks(practiceTimeout)
        main.postDelayed(practiceTimeout, seconds * 1000L)
        AppState.changed()
    }

    private val practiceTimeout = Runnable {
        if (AppState.practiceState != null) { AppState.log("Practice ended"); endPractice() }
    }

    fun endPractice() {
        AppState.practiceState = null
        updateSensor()
        main.removeCallbacks(practiceTimeout)
        AppState.changed()
    }

    private fun practiceEvent(e: PracticeEvent, n: Int = 0) { practiceListener?.invoke(e, n) }

    fun applySettings() {
        val (n, s) = settings.thresholds()
        detector.setThresholds(n, s)
        detector.setHangUpSeconds(settings.hangUpSeconds)
        if (::link.isInitialized) updateSensor()
        axesFor = AppState.deviceName
        detector.setHeadAxes(settings.headAxes(axesFor))
        detector.setUpright(settings.upright(axesFor))
    }

    private var axesFor = ""
    // Practice diagnostics: the biggest movement seen each second, so the log shows how close
    // a nod / shake / tilt came to counting.
    private var peakStart = 0L
    private var peakNod = 0.0; private var peakTurn = 0.0; private var peakTilt = 0.0; private var peakSamples = 0

    private fun practicePeaks(mode: GestureDetector.Mode) {
        val ms = ms0()
        peakNod = maxOf(peakNod, kotlin.math.abs(detector.nodDeviation))
        peakTurn = maxOf(peakTurn, kotlin.math.abs(detector.shakeDeviation))
        peakTilt = maxOf(peakTilt, detector.tiltAngle)
        peakSamples++
        if (ms - peakStart >= 1000) {
            if (peakStart != 0L) {
                val (n, t) = settings.thresholds()
                AppState.detail("Practice (${mode.name.lowercase()}): biggest nod %.2f (needs %.2f) · turn %.2f (needs %.2f) · tilt %.2f (needs 0.30) · %d samples, axes %s"
                    .format(peakNod, n, peakTurn, t, peakTilt, peakSamples, detector.axesSource))
            }
            peakStart = ms; peakNod = 0.0; peakTurn = 0.0; peakTilt = 0.0; peakSamples = 0
        }
    }

    private var warnedAxes = false
    private var lastAnswerMs = 0L

    // During real calls: how much head-tracking data arrives and how far you tilted, every 3 s
    private var callSamples = 0
    private var callPeakTilt = 0.0
    private var callPeakAbs = -9.0
    private var callLogMs = 0L

    private fun callDiagnostics() {
        callSamples++
        callPeakTilt = maxOf(callPeakTilt, detector.tiltAngle)
        if (!detector.absTilt.isNaN()) callPeakAbs = maxOf(callPeakAbs, detector.absTilt)
        val ms = ms0()
        if (ms - callLogMs >= 3000) {
            AppState.detail("In call: %.0f head-tracking samples/s · biggest left tilt %.2f (needs 0.20), from upright %.2f (needs 0.10)%s".format(
                callSamples * 1000.0 / (ms - callLogMs), callPeakTilt, callPeakAbs, if (detector.drifting) " · sensor drifting" else ""))
            callSamples = 0; callPeakTilt = 0.0; callPeakAbs = -9.0; callLogMs = ms
        }
    }
    /** While a call rings: how big the nods / shakes were, so a missed answer can be explained. */
    private var ringPeakNod = 0.0
    private var ringPeakShake = 0.0
    private var ringSamples = 0
    private var ringLogMs = 0L
    private fun ringDiagnostics() {
        ringSamples++
        ringPeakNod = maxOf(ringPeakNod, kotlin.math.abs(detector.nodDeviation))
        ringPeakShake = maxOf(ringPeakShake, kotlin.math.abs(detector.shakeDeviation))
        val ms = ms0()
        if (ringLogMs == 0L) ringLogMs = ms
        if (ms - ringLogMs >= 2000) {
            AppState.detail("Ringing: %.0f samples/s · biggest nod %.2f (needs %.2f) · shake %.2f (needs %.2f)%s, axes %s".format(
                ringSamples * 1000.0 / (ms - ringLogMs), ringPeakNod, detector.nodThreshold, ringPeakShake, detector.shakeThreshold,
                if (detector.drifting) " · sensor drifting" else "", detector.axesSource))
            ringSamples = 0; ringPeakNod = 0.0; ringPeakShake = 0.0; ringLogMs = ms
        }
    }
    private var wasDrifting = false
    private var toldDrift = false
    private var driftSinceMs = 0L
    private val DRIFT_TELL_MS = 15_000L
    val sensorDrifting get() = detector.drifting
    private var loggedAxes = false
    private var axesSamples = 0

    /** Set by the calibration screen: receives every orientation sample (w, x, y, z). */
    @Volatile var calibrationListener: ((DoubleArray) -> Unit)? = null
        set(v) { field = v; main.post { updateSensor() } }

    /** Run the buds' motion sensor only when something can use it: a call ringing or in
     *  progress, a music / video app open, or calibrating, practising or the Live readout.
     *  It used to stream all the time – even with head gestures switched off – which drained
     *  both buds (about 54 readings a second over Bluetooth). */
    // ---------------------------------------------------- motion recording (for tuning)
    //
    // 60 s of the raw head-tracking data, saved to Downloads, so a missed nod or shake while
    // walking can be looked at sample by sample. Same format as the test recordings:
    // time ms, gesture (-1 none, 1 nod, 2 shake), w, x, y, z.

    private var recording: StringBuilder? = null
    private var recordStart = 0L
    val isRecording get() = recording != null || recordPending

    private var recordPending = false

    fun startMotionRecording() {
        if (isRecording) return
        recordPending = true
        updateSensor()
        speaker().say("Recording starts in 5 seconds. Walk, and nod and shake as you normally would.")
        AppState.log("Motion recording: starts in 5 s")
        main.postDelayed({
            recordPending = false
            recording = StringBuilder(); recordStart = SystemClock.elapsedRealtime()
            speaker().say("Recording")
            main.postDelayed({ finishMotionRecording() }, 60_000)
        }, 5_000)
    }

    private fun recordSample(q: FloatArray, g: GestureDetector.Gesture?) {
        val sb = recording ?: return
        val label = when (g) { GestureDetector.Gesture.NOD -> 1; GestureDetector.Gesture.SHAKE -> 2; else -> -1 }
        sb.append(SystemClock.elapsedRealtime() - recordStart).append(',').append(label).append(',')
            .append(q[3]).append(',').append(q[0]).append(',').append(q[1]).append(',').append(q[2]).append('\n')
    }

    private fun finishMotionRecording() {
        val sb = recording ?: return
        recording = null
        updateSensor()
        val name = "buds_motion_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date()) + ".csv"
        val ok = try {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            uri != null && contentResolver.openOutputStream(uri)?.use { it.write(sb.toString().toByteArray()); true } == true
        } catch (e: Exception) { AppState.detail("Motion recording: ${e.message}"); false }
        val lines = sb.count { it == '\n' }
        if (ok) { AppState.log("Motion recording saved to Downloads: $name ($lines samples)"); speaker().say("Recording saved") }
        else { AppState.log("Motion recording couldn't be saved"); speaker().say("Recording couldn't be saved") }
    }

    fun updateSensor() {
        val wearingNow = Buds.placementL == BudsProtocol.Placement.WEARING || Buds.placementR == BudsProtocol.Placement.WEARING
        val needed = isRecording || calibrationListener != null ||
            (settings.lookUpAssistant && settings.gesturesOn && wearingNow) ||   // look up for Gemini: any time you wear them AppState.practiceState != null || AppState.gesturesPageVisible ||
            (settings.gesturesOn && (AppState.callState != CallState.IDLE ||
                CallNotificationListener.instance?.hasPlayers() != false))
        link.setSensorWanted(needed)
    }

    /** Rotation between two orientations, in the earbud's frame (for calibration). */
    fun rotationBetween(a: DoubleArray, b: DoubleArray) = detector.rotationBetween(a, b)
    val gestureAxesDontFit get() = detector.defaultsDontFit
    val gestureAxesSource get() = detector.axesSource

    fun setTouchAndHoldOther(enable: Boolean): Boolean = link.setTouchAndHoldOther(enable)

    /** Locks/unlocks all touch controls (e.g. wet hands, washing face, rain). */
    fun setTouchpadLock(lock: Boolean): Boolean {
        val ok = link.setTouchpadLock(lock)
        if (ok) {
            AppState.log(if (lock) "Touch controls locked" else "Touch controls unlocked")
            updateNotification(if (lock) "Touch locked – head gestures still work" else "Touch unlocked")
            TouchLockTile.refresh(this)
        } else AppState.log("Couldn't change touch lock – buds not connected")
        return ok
    }

    fun toggleTouchpadLock(): Boolean = setTouchpadLock(AppState.touchLocked != true)

    private fun now() = SystemClock.elapsedRealtime() / 1000.0
    private fun ms0() = SystemClock.elapsedRealtime()

    // ---------------------------------------------------- call state (main thread)

    private var announcer: CallAnnouncer? = null
    private fun speaker() = announcer ?: CallAnnouncer(this).also { announcer = it }

    // ---------------------------------------------------- touch & hold during calls

    /** In a call, touch & hold is switched to "Other" so the app hears it and can end the call;
     *  afterwards the buds' own setting (e.g. Volume) is put back. */
    private fun updateHoldForCall(state: CallState) {
        if (!Buds.connected) return
        val restore = settings.touchToRestore
        val wanted = settings.holdEndsCalls && (state == CallState.IN_CALL || (state == CallState.RINGING && settings.holdDeclines))
        if (wanted) {
            if (restore == null && Buds.touchL != BudsProtocol.TOUCH_OTHER_L) {
                val was = Buds.touchL
                settings.touchToRestore = "${Buds.touchL},${Buds.touchR}"
                if (link.setTouchOptions(BudsProtocol.TOUCH_OTHER_L, BudsProtocol.TOUCH_OTHER_R))
                    AppState.detail("Call: touch & hold now ends the call (was ${Buds.touchLabel(was)})")
                else settings.touchToRestore = null
            }
        } else if (!wanted && state != CallState.IN_CALL && restore != null) {
            val (l, r) = restore.split(",").map { it.toIntOrNull() ?: BudsProtocol.TOUCH_VOLUME }
            if (link.setTouchOptions(l, r)) {
                settings.touchToRestore = null
                AppState.detail("Call ended: touch & hold back to ${Buds.touchLabel(l)}")
            }
        }
    }

    // ---------------------------------------------------- "are gestures working?" check

    // Music "playing" but silent: with two pairs, the pair left in its case can take the
    // Bluetooth connection, and the sound goes there. Say so instead of leaving you guessing.
    private var notWornPlayingSince = 0L
    private var lastWrongBudsMs = 0L
    private fun wrongBudsCheck(wearing: Boolean, t: Long) {
        val playing = Buds.connected && !wearing &&
            (Buds.placementL != BudsProtocol.Placement.DISCONNECTED || Buds.placementR != BudsProtocol.Placement.DISCONNECTED) &&
            CallNotificationListener.instance?.isPlaying() == true
        if (!playing) { notWornPlayingSince = 0L; return }
        if (notWornPlayingSince == 0L) notWornPlayingSince = t
        if (t - notWornPlayingSince > 6000 && t - lastWrongBudsMs > 300_000) {
            lastWrongBudsMs = t
            val where = if (Buds.placementL == BudsProtocol.Placement.IN_CASE || Buds.placementL == BudsProtocol.Placement.CLOSED_CASE ||
                Buds.placementR == BudsProtocol.Placement.IN_CASE || Buds.placementR == BudsProtocol.Placement.CLOSED_CASE) "in their case" else "not in your ears"
            val msg = "Music is playing on ${AppState.deviceName}, which are $where"
            AppState.log(msg)
            warnWrongBuds(msg)
        }
    }

    private fun warnWrongBuds(msg: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("buds_wrong_pair", "Music going to the other buds", NotificationManager.IMPORTANCE_HIGH))
        try {
            nm.notify(4712, Notification.Builder(this, "buds_wrong_pair")
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("Can't hear anything?")
                .setContentText("$msg. Close that case's lid or turn its Bluetooth off.")
                .setStyle(Notification.BigTextStyle().bigText("$msg. Close that case's lid, or disconnect them in Bluetooth settings, so the pair in your ears connects."))
                .setAutoCancel(true).build())
        } catch (_: SecurityException) {}
    }

    private var downSince = 0L
    private var saidDown = false
    private var lastSaidDownMs = 0L
    // ---------------------------------------------------- low battery
    //
    // A worn bud can switch off with 20–30 % still showing (0BAE's right bud on 13 Dec went
    // 25 → 21 % in 2½ minutes, then off), so say so in good time. Once per bud, again only
    // after it's been charged past the level.

    private val warnedLow = mutableSetOf<String>()

    private fun lowBatteryCheck() {
        val at = settings.lowBatteryWarn
        if (at <= 0 || !Buds.connected) return
        for ((side, level, place) in listOf(
            Triple("Left", Buds.batteryL, Buds.placementL), Triple("Right", Buds.batteryR, Buds.placementR))) {
            val key = AppState.deviceName + side
            if (level > at + 5) warnedLow -= key
            if (level in 1..at && place == BudsProtocol.Placement.WEARING && key !in warnedLow) {
                warnedLow += key
                AppState.log("$side earbud at $level % – it may switch off soon")
                speaker().say("$side earbud low, $level percent")
            }
        }
    }

    private val healthCheck = object : Runnable {
        override fun run() {
            main.postDelayed(this, 2000)
            updateSensor()
            lowBatteryCheck()
            val btConnected = BudsConnectReceiver.budsConnectedNow(this@GestureService)
            val wearing = Buds.placementL == BudsProtocol.Placement.WEARING || Buds.placementR == BudsProtocol.Placement.WEARING
            val reason = when {
                !settings.gesturesOn || !btConnected -> null      // switched off, or buds really gone
                !Buds.connected -> "the app lost the buds' settings channel"
                !wearing -> null
                !link.sensorWanted -> null
                link.msSinceData > 5000 -> "the buds stopped sending head movement"
                detector.drifting -> "the buds' motion sensor is spinning"
                else -> null
            }
            val t = SystemClock.elapsedRealtime()
            wrongBudsCheck(wearing, t)
            if (reason == null) {
                if (saidDown && settings.speakStatus) speaker().say("Head gestures are back")
                if (saidDown) { AppState.log("Head gestures working again"); updateNotification("Head gestures working") }
                downSince = 0; saidDown = false
                // a call ended while the buds were away: put touch & hold back now
                if (AppState.callState == CallState.IDLE && settings.touchToRestore != null) updateHoldForCall(CallState.IDLE)
                return
            }
            if (downSince == 0L) downSince = t
            if (!saidDown && t - downSince > 8000) {
                saidDown = true
                AppState.log("Head gestures not working – $reason")
                updateNotification("Head gestures not working – $reason")
                if (settings.speakStatus && t - lastSaidDownMs > 180_000) {
                    lastSaidDownMs = t
                    speaker().say("Head gestures paused")
                }
            }
        }
    }
    private var lastCallState = CallState.IDLE

    // ---------------------------------------------------- phone caller's name
    //
    // The phone's dialer notification doesn't carry the caller (realme: no title), so the
    // number comes from the phone-state broadcast (Android only includes it with call log
    // permission) and the name from contacts (contacts permission). Both are optional.

    @Volatile private var ringingNumber: String? = null

    private val phoneStateReceiver = object : android.content.BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            when (i.getStringExtra(android.telephony.TelephonyManager.EXTRA_STATE)) {
                android.telephony.TelephonyManager.EXTRA_STATE_RINGING ->
                    i.getStringExtra(android.telephony.TelephonyManager.EXTRA_INCOMING_NUMBER)?.takeIf { it.isNotBlank() }?.let { ringingNumber = it }
                android.telephony.TelephonyManager.EXTRA_STATE_IDLE -> ringingNumber = null
            }
        }
    }

    /** Saved name for the ringing phone number, the number if it isn't saved, or null if unknown. */
    private fun phoneCaller(): String? {
        val number = ringingNumber
        if (number == null) {
            if (checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                AppState.detail("Caller's number not available – allow call log access (Head gestures → Say who's calling)")
            return null
        }
        if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            AppState.detail("Can't look up the caller's name – allow contacts access")
            return number
        }
        return try {
            val uri = android.net.Uri.withAppendedPath(android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI, android.net.Uri.encode(number))
            contentResolver.query(uri, arrayOf(android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: number
        } catch (e: Exception) { AppState.detail("Contact lookup failed: ${e.message}"); number }
    }

    fun onCallChanged(state: CallState, app: String?) {
        if (state == CallState.RINGING && lastCallState != CallState.RINGING && settings.announceCalls) {
            val wearing = Buds.placementL == BudsProtocol.Placement.WEARING || Buds.placementR == BudsProtocol.Placement.WEARING
            if (wearing) {
                val l = CallNotificationListener.instance
                // the notification may arrive a moment after the phone starts ringing
                main.postDelayed({
                    if (AppState.callState == CallState.RINGING) {
                        val app = AppState.callApp?.let { l?.appLabel(it) }
                        val isPhone = AppState.callApp == null || app == "Phone" || isPhoneApp(AppState.callApp)
                        speaker().announce(l?.ringingCaller ?: if (isPhone) phoneCaller() else null, app)
                    }
                }, 700)
            }
        }
        if (state != CallState.RINGING) announcer?.stop()
        if (state == CallState.RINGING && lastCallState != CallState.RINGING) { ringLogMs = 0L; ringPeakNod = 0.0; ringPeakShake = 0.0; ringSamples = 0 }
        lastCallState = state
        if (state == CallState.IN_CALL) {
            callSamples = 0; callPeakTilt = 0.0; callLogMs = ms0()
            AppState.detail("In a call: tilt hang-up ${if (settings.tiltHangUp) "on" else "OFF"}, " +
                "test mode ${if (settings.testMode) "ON (won't really hang up)" else "off"}, head gestures ${if (settings.gesturesOn) "on" else "OFF"}")
        }
        stopTapCatcher()
        updateHoldForCall(state)
        updateSensor()
    }

    // ---------------------------------------------------- BudsLink events (background thread)

    override fun onQuaternion(q: FloatArray) {
        val mode = when (AppState.gestureCallState()) {
            CallState.RINGING -> GestureDetector.Mode.SINGLE
            CallState.IN_CALL -> GestureDetector.Mode.IN_CALL
            CallState.IDLE -> if (settings.singleMusic) GestureDetector.Mode.SINGLE else GestureDetector.Mode.DOUBLE
        }
        if (AppState.deviceName != axesFor) { applySettings(); loggedAxes = false; axesSamples = 0 }   // other pair: its own calibration
        calibrationListener?.let { cl ->
            val n = sqrt(q.sumOf { (it * it).toDouble() })
            cl(doubleArrayOf(q[3] / n, q[0] / n, q[1] / n, q[2] / n))
        }
        detector.lookUpEnabled = settings.lookUpAssistant && settings.gesturesOn &&
            AppState.gestureCallState() == CallState.IDLE && !AppState.practising
        val g = detector.feed(now(), q[0].toDouble(), q[1].toDouble(), q[2].toDouble(), q[3].toDouble(), mode)
        recordSample(q, g)
        detector.nearMiss?.let { miss ->
            detector.nearMiss = null
            // only while music isn't playing for nods (that's when a nod should do something)
            if (!miss.startsWith("Nod") || CallNotificationListener.instance?.isPlaying() != true) AppState.detail(miss)
        }
        if (!loggedAxes && detector.orientation != null && ++axesSamples > 40) {
            loggedAxes = true
            AppState.detail("Head axes: ${detector.axesSource} (built-in fit %.2f, up %s)".format(
                detector.builtInFit, detector.up.joinToString(", ") { "%.2f".format(it) }))
        }
        if (detector.drifting != wasDrifting) {
            wasDrifting = detector.drifting
            if (wasDrifting) {
                driftSinceMs = ms0(); toldDrift = false
                AppState.detail("Head tracking paused – the sensor keeps turning")
            } else if (toldDrift) AppState.log("Head tracking is steady again")
            else AppState.detail("Head tracking steady again after %.0f s".format((ms0() - driftSinceMs) / 1000.0))
        }
        // only a long spin is the sensor fault; a short one is usually you turning round
        if (wasDrifting && !toldDrift && ms0() - driftSinceMs > DRIFT_TELL_MS) {
            toldDrift = true
            AppState.log("Head tracking paused – the buds' motion sensor is spinning on its own. " +
                "Put both buds in the case, close the lid for 10 s, then put them back in.")
            updateNotification("Head tracking paused – reset the buds in the case")
        }
        if (detector.defaultsDontFit && !warnedAxes) {
            warnedAxes = true
            AppState.log("These buds sit differently from the built-in head settings – calibrate in Head gestures for best results")
        }
        if (calibrationListener != null || (!settings.gesturesOn && !AppState.practising)) {
            if (ms0() - lastUiMs > 200) { AppState.nodDev = detector.nodDeviation; AppState.shakeDev = detector.shakeDeviation
                AppState.tiltDev = detector.tiltAngle; AppState.changed(); lastUiMs = ms0() }
            return
        }
        val ms = SystemClock.elapsedRealtime()
        if (ms - lastUiMs > 200) {
            AppState.nodDev = detector.nodDeviation
            AppState.shakeDev = detector.shakeDeviation
            AppState.tiltDev = detector.tiltAngle
            AppState.changed()
            lastUiMs = ms
        }
        if (AppState.practising) practicePeaks(mode)
        else if (AppState.callState == CallState.IN_CALL) callDiagnostics()
        else if (AppState.callState == CallState.RINGING) ringDiagnostics()
        if (g != null) {
            AppState.detail("Detected $g (${mode.name.lowercase()}): nod %+.2f turn %+.2f tilt %+.2f, axes ${detector.axesSource}".format(
                detector.nodDeviation, detector.shakeDeviation, detector.tiltAngle))
            main.post { onGesture(g, mode) }
        }
    }

    override fun onWearChanged() {
        lastWearChange = now()
        // Wait a moment so adjusting a bud in your ear doesn't pause and resume the music
        main.removeCallbacks(wearCheck)
        main.postDelayed(wearCheck, 1500)
    }

    // ---------------------------------------------------- wear detection (main thread)

    private var wasWorn: Boolean? = null
    private var pausedApps: List<String> = emptyList()

    private val wearCheck = Runnable {
        if (!Buds.connected) { wasWorn = null; return@Runnable }
        val worn = Buds.placementL == BudsProtocol.Placement.WEARING || Buds.placementR == BudsProtocol.Placement.WEARING
        val before = wasWorn
        wasWorn = worn
        if (before == null || before == worn) return@Runnable
        val listener = CallNotificationListener.instance
        val inCall = AppState.callState != CallState.IDLE
        if (!worn) {
            if (!settings.pauseOnRemove || inCall) return@Runnable
            if (listener == null) { AppState.log("Buds taken out – can't pause (notification access off)"); return@Runnable }
            pausedApps = listener.pausePlaying()
            if (pausedApps.isNotEmpty()) AppState.log("Buds taken out → paused")
        } else {
            val apps = pausedApps
            pausedApps = emptyList()
            if (!settings.resumeOnWear || inCall || apps.isEmpty() || listener == null) return@Runnable
            val resumed = listener.resume(apps)
            if (resumed.isNotEmpty()) AppState.log("Buds back in → resumed ${resumed.joinToString()}")
        }
    }

    override fun onTouchAndHold(side: String) { main.post { onHold(side) } }
    override fun onTouchSignal() { detector.touched() }

    override fun onBudsSettings() { main.post { restoreTouchChoice() } }

    /** Put this pair's touch & hold back to what was chosen for it, e.g. if a call ended while
     *  the buds were away and they still had "Other" from it. */
    private fun restoreTouchChoice() {
        // buds connected during a call: switch touch & hold for the call now
        if (AppState.callState != CallState.IDLE) { updateHoldForCall(AppState.callState); return }
        val dev = AppState.deviceName
        val pending = settings.touchToRestore?.split(",")?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
        val want = settings.touchPref(dev) ?: pending ?: return
        if (want.first == Buds.touchL && want.second == Buds.touchR) { settings.touchToRestore = null; return }
        if (link.setTouchOptions(want.first, want.second)) {
            settings.touchToRestore = null
            AppState.log("Touch & hold set back to ${Buds.touchLabel(want.first)} for $dev")
        }
    }

    override fun onTap(left: Boolean, count: Int) { main.post { handleTap(if (left) "left" else "right", count) } }

    // ---------------------------------------------------- touch & hold volume speed
    //
    // With touch & hold set to Volume the buds change the volume themselves, one step about
    // every second, and that speed can't be changed on the buds. So while a finger is held,
    // each step the buds make is followed by extra steps the same way (fast), or every other
    // one is undone (slow).

    private var holdUntil = 0L
    private var holdSteps = 0
    private var ownVolumeChanges = 0

    override fun onHoldTick(left: Boolean) {
        main.post {
            val now = SystemClock.elapsedRealtime()
            if (now > holdUntil) holdSteps = 0
            holdUntil = now + 1600
        }
    }

    private val volumeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return
            if (ownVolumeChanges > 0) { ownVolumeChanges--; return }
            val speed = settings.holdVolumeSpeed
            if (speed == 1 || SystemClock.elapsedRealtime() > holdUntil) return
            val now = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
            val prev = i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
            if (now < 0 || prev < 0 || now == prev) return
            val dir = if (now > prev) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            holdSteps++
            try {
                when (speed) {
                    0 -> if (holdSteps % 2 == 0) {   // undo every other step: half speed
                        ownVolumeChanges++
                        am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                            if (dir == AudioManager.ADJUST_RAISE) AudioManager.ADJUST_LOWER else AudioManager.ADJUST_RAISE, 0)
                    }
                    else -> repeat(speed - 1) { ownVolumeChanges++; am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0) }
                }
            } catch (e: Exception) { AppState.detail("Hold volume: ${e.message}") }
        }
    }

    /** Double tap during a call ends it – for WhatsApp too (the buds' own double tap only reaches
     *  phone calls). The buds report taps on their settings channel, which this app reads. */
    private fun handleTap(side: String, count: Int) {
        val what = when (count) { 1 -> "Tap"; 2 -> "Double tap"; else -> "Triple tap" }
        AppState.detail("$what ($side)")
        val state = AppState.callState
        if (count == 1 && state == CallState.IDLE) tapForShortVideo()
        if (count != 2 || state == CallState.IDLE || !settings.doubleTapEnds) return
        val ringing = state == CallState.RINGING
        if (settings.testMode) { AppState.log("Double tap ($side) – would ${if (ringing) "decline" else "hang up"} (test mode)"); return }
        val l = CallNotificationListener.instance
        val res = (if (ringing) l?.decline() else l?.hangUp()) ?: "Couldn't end the call (notification access off)"
        AppState.log("Double tap ($side) → $res")
        updateNotification(res)
    }

    /** Single tap in YouTube Shorts / Instagram Reels: the buds' play/pause press doesn't reach
     *  them, so tap the screen instead. Wait a moment first: if the press did pause / play the
     *  app (a normal YouTube video), leave it; if it started some other player by mistake
     *  (Spotify, say), pause that again. */
    private fun tapForShortVideo() {
        val screen = ScreenTapService.instance ?: return
        val app = screen.shortVideoAppInFront() ?: return
        val l = CallNotificationListener.instance
        val before = l?.sessionStates() ?: emptyMap()
        main.postDelayed({
            if (screen.shortVideoAppInFront() != app) return@postDelayed
            val after = l?.sessionStates() ?: emptyMap()
            val started = after.filter { (pkg, st) -> pkg != app && st == android.media.session.PlaybackState.STATE_PLAYING &&
                before[pkg] != android.media.session.PlaybackState.STATE_PLAYING }.keys
            if (started.isNotEmpty()) { l?.pausePackages(started); AppState.detail("Tap started ${started.joinToString()} – paused it again") }
            if (after[app] != before[app]) { AppState.detail("Tap → ${l?.appLabel(app)} handled it itself"); return@postDelayed }
            val ok = screen.tapMiddle()
            AppState.log("Tap → ${if (ok) "tapped the screen" else "couldn't tap the screen"} (${l?.appLabel(app) ?: app})")
        }, 500)
    }

    // ---------------------------------------------------- head gestures (main thread)

    /** Gemini (or whichever assistant is the phone's default), listening through the buds.
     *  Starting it from the background needs "Display over other apps". */
    private fun startAssistant(): String {
        if (!android.provider.Settings.canDrawOverlays(this))
            return "couldn't start Gemini – allow \"Display over other apps\" for Buds Gestures"
        for (action in listOf(Intent.ACTION_ASSIST, Intent.ACTION_VOICE_COMMAND)) {
            try {
                startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return "started Gemini"
            } catch (_: android.content.ActivityNotFoundException) {
            } catch (e: Exception) { AppState.detail("Assistant ($action): ${e.message}") }
        }
        return "couldn't start Gemini – is it set as the phone's assistant?"
    }

    private fun onGesture(g: GestureDetector.Gesture, mode: GestureDetector.Mode) {
        val state = AppState.gestureCallState()
        val practice = AppState.practising

        // In a call: tilt head left and hold -> beep every second -> hang up after 3 s
        when (g) {
            GestureDetector.Gesture.TILT_TICK -> {
                if (!settings.tiltHangUp && !practice) return
                val secs = detector.tiltSeconds
                if (secs == 1) AppState.log("Head tilted left – keep holding to hang up")
                AppState.detail("Tilt held $secs s")
                countdownBeep(practice, last = false)
                if (practice) practiceEvent(PracticeEvent.TICK, secs)
                return
            }
            GestureDetector.Gesture.TILT_CANCEL -> {
                if (settings.tiltHangUp || practice) AppState.log("Tilt released early – call continues")
                if (practice) practiceEvent(PracticeEvent.CANCELLED)
                return
            }
            GestureDetector.Gesture.TILT_HANGUP -> {
                if (!settings.tiltHangUp && !practice) return
                countdownBeep(practice, last = true)
                if (practice) {
                    AppState.log("Practice: tilt held – would hang up ✓"); endPractice()
                    practiceEvent(PracticeEvent.HUNG_UP); return
                }
                if (settings.testMode) { AppState.log("Tilt held – would hang up (test mode)"); return }
                val r = CallNotificationListener.instance?.hangUp() ?: "Couldn't hang up (notification access off)"
                AppState.log("Tilt held → $r"); updateNotification(r)
                return
            }
            GestureDetector.Gesture.LOOK_UP -> {
                val wearingNow = Buds.placementL == BudsProtocol.Placement.WEARING || Buds.placementR == BudsProtocol.Placement.WEARING
                if (!wearingNow) return
                if (settings.testMode) { AppState.log("Looked up – would start Gemini (test mode)"); return }
                beep(ToneGenerator.TONE_PROP_ACK, 120, AudioManager.STREAM_MUSIC)
                AppState.log("Looked up → ${startAssistant()}")
                return
            }
            else -> {}
        }

        val nod = g == GestureDetector.Gesture.NOD
        val name = (if (mode == GestureDetector.Mode.SINGLE) "" else "Double ") + (if (nod) "nod" else "shake")
        val wearing = Buds.placementL == BudsProtocol.Placement.WEARING || Buds.placementR == BudsProtocol.Placement.WEARING
        if (!wearing && !practice) { AppState.log("$name ignored – buds not in your ears"); return }
        if (practice) {
            if (state == CallState.RINGING) {
                AppState.log("Practice: $name – would ${if (nod) "answer" else "decline"} ✓")
                beep(ToneGenerator.TONE_PROP_ACK, 150, AudioManager.STREAM_MUSIC)
                endPractice()
                practiceEvent(if (nod) PracticeEvent.ANSWERED else PracticeEvent.DECLINED)
            } else AppState.log("Practice: $name ignored (head gestures are off during a call – tilt left & hold instead)")
            return
        }
        if (settings.testMode) {
            val playing = CallNotificationListener.instance?.isPlaying() == true
            val would = when (state) {
                CallState.RINGING -> if (nod) "answer" else "decline"
                CallState.IN_CALL -> null
                CallState.IDLE -> when { nod && !playing -> "play"; !nod -> "pause"; else -> null }
            }
            // Only beep when the gesture would really do something, so stray movements stay quiet
            if (would == null) { AppState.detail("$name detected – nothing to do (test mode)"); return }
            AppState.log("$name detected – would $would (test mode)")
            beep(ToneGenerator.TONE_PROP_ACK, 150, AudioManager.STREAM_MUSIC)
            return
        }
        val listener = CallNotificationListener.instance
        if (listener == null) { AppState.log("$name detected, but notification access is off"); return }

        // WhatsApp can take several seconds to connect after Answer – don't press it again
        if (state == CallState.RINGING && SystemClock.elapsedRealtime() - lastAnswerMs < 10_000) {
            AppState.log("$name – already answering, waiting for the call to connect"); return
        }
        val hadPlayers = listener.hasPlayers()
        val result: String? = when (state) {
            CallState.RINGING -> if (!settings.callGestures) null else if (nod) {
                lastAnswerMs = SystemClock.elapsedRealtime(); listener.answer()
            } else listener.decline()
            CallState.IN_CALL -> null
            CallState.IDLE -> when {
                !settings.mediaGestures -> null
                !hadPlayers && !nod -> null   // nothing to pause
                nod -> if (listener.isPlaying()) null else listener.play()
                // pause() falls back to the media key, so players that don't show a session still pause
                else -> listener.pause()
            }
        }
        if (result == null && state == CallState.IDLE) {
            AppState.log("$name → ignored (" + (when { !settings.mediaGestures -> "music gestures are off"; !hadPlayers -> "no music or video app open"
                else -> "already playing: ${listener.describeSessions()}" }) + ")")
        } else AppState.log("$name → ${result ?: "ignored"}")
        val tone = if (nod) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_PROMPT
        result?.let {
            updateNotification(it)
            if (state == CallState.IDLE) {
                // Music: beep only once the music has really started or stopped, so a beep
                // always means it worked. (16 Dec: YouTube stayed paused, and every false nod
                // while moving about sent Play again and beeped, every few seconds.)
                main.postDelayed({
                    val playing = listener.isPlaying()
                    if (playing == nod) beep(tone, 120, AudioManager.STREAM_MUSIC)
                    else AppState.log(if (nod) "Nothing started playing – no beep" + (if (!hadPlayers) " (open a music or video app first)" else "")
                        else "Still playing – no beep")
                }, 1200)
                return
            }
            // Calls: a short confirmation tone in the buds, so you know it worked
            beep(tone, 120, AudioManager.STREAM_MUSIC)
        }
    }

    // ---------------------------------------------------- touch & hold ("Other" mode)

    private fun onHold(sideName: String) {
        if (now() - lastWearChange < WEAR_IGNORE_S) {
            AppState.log("Touch & hold ignored (earbud was being adjusted)")
            return
        }
        AppState.detail("Touch & hold signal from $sideName bud")
        val state = AppState.callState
        if (state == CallState.RINGING && settings.holdDeclines) {
            if (settings.testMode) { AppState.log("Touch & hold ($sideName) – would decline (test mode)"); return }
            val res = CallNotificationListener.instance?.decline() ?: "Couldn't decline (notification access off)"
            AppState.log("Touch & hold → $res"); updateNotification(res); return
        }
        if (state == CallState.IN_CALL && settings.holdEndsCalls) {
            if (settings.testMode) { AppState.log("Touch & hold ($sideName) – would hang up (test mode)"); return }
            val res = CallNotificationListener.instance?.hangUp() ?: "Couldn't hang up (notification access off)"
            AppState.log("Touch & hold → $res"); updateNotification(res); return
        }
        val action = if (sideName == "left") settings.leftHold else settings.rightHold
        if (state != CallState.IDLE && action != HoldAction.VOLUME_UP && action != HoldAction.VOLUME_DOWN) {
            AppState.log("Touch & hold ($sideName) – ignored during a call"); return
        }
        if (settings.testMode) { AppState.log("Touch & hold ($sideName) – would ${action.label.lowercase()} (test mode)"); return }
        AppState.log("Touch & hold ($sideName) → ${runHoldAction(action, state)}")
    }

    private fun runHoldAction(action: HoldAction, state: CallState): String {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = if (state == CallState.IDLE) AudioManager.STREAM_MUSIC else AudioManager.STREAM_VOICE_CALL
        return when (action) {
            HoldAction.NONE -> "nothing"
            HoldAction.VOLUME_UP, HoldAction.VOLUME_DOWN -> {
                val dir = if (action == HoldAction.VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                // In a WhatsApp / app call the phone is in "communication" mode even though our
                // own call state may lag behind, so check the audio mode too.
                val inCall = state != CallState.IDLE || am.mode == AudioManager.MODE_IN_COMMUNICATION || am.mode == AudioManager.MODE_IN_CALL
                val s = if (inCall) AudioManager.STREAM_VOICE_CALL else stream
                val before = am.getStreamVolume(s)
                repeat(2) { am.adjustStreamVolume(s, dir, if (it == 1) AudioManager.FLAG_SHOW_UI else 0) }
                // Some phones keep Bluetooth call volume separately – fall back to "whatever is playing"
                if (am.getStreamVolume(s) == before) repeat(2) { am.adjustVolume(dir, if (it == 1) AudioManager.FLAG_SHOW_UI else 0) }
                "${action.label} (${if (inCall) "call" else "media"} volume ${before} → ${am.getStreamVolume(s)} of ${am.getStreamMaxVolume(s)})"
            }
            HoldAction.PLAY_PAUSE -> {
                val l = CallNotificationListener.instance ?: return "notification access off"
                if (l.isPlaying()) l.pause() else l.play()
            }
            HoldAction.ASSISTANT -> {
                // Opening an app from the background is allowed because the app may draw over
                // other apps (the connect pop-up permission)
                val ctx: Context = this
                try {
                    ctx.startActivity(Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "assistant opened"
                } catch (e: Exception) { "couldn't open the assistant: ${e.message}" }
            }
        }
    }

    private fun onEarbudKey(keyCode: Int) {
        val state = AppState.callState
        AppState.log("Earbud button: ${keyName(keyCode)} (call ${state.name.lowercase().replace('_', ' ')})")
        if (!doubleTap.onKey(now(), keyCode)) return
        val action = when (state) {
            CallState.RINGING -> "answer"
            CallState.IN_CALL -> "end call"
            CallState.IDLE -> return
        }
        if (settings.testMode) { AppState.log("Double tap – would $action (test mode)"); return }
        val listener = CallNotificationListener.instance ?: run { AppState.log("Notification access is off"); return }
        val r = if (state == CallState.RINGING) listener.answer() else listener.hangUp()
        AppState.log("Double tap → $r"); updateNotification(r)
    }

    // ---------------------------------------------------- catching earbud taps during app calls

    /**
     * During WhatsApp-style calls Android's call system doesn't know about the call, so the
     * Buds' taps may arrive as media buttons. We hold a media session for the duration of
     * the call so those buttons come to us. A short bit of silence makes Android route
     * media buttons to this app.
     */
    private fun startTapCatcher() {
        if (session != null) return
        val s = MediaSession(this, "BudsGesturesCallControls")
        s.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(intent: Intent): Boolean {
                val ev = keyEventOf(intent)
                if (ev != null && ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) onEarbudKey(ev.keyCode)
                return true
            }
        })
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT)
            .setState(PlaybackState.STATE_PLAYING, 0, 1f)
            .build())
        s.isActive = true
        session = s
        playSilence()
        AppState.log("Listening for earbud taps during this call")
    }

    private fun keyEventOf(intent: Intent): KeyEvent? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        else legacyKeyEvent(intent)

    @Suppress("DEPRECATION")
    private fun legacyKeyEvent(intent: Intent): KeyEvent? = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)

    private fun stopTapCatcher() {
        session?.let {
            it.isActive = false
            it.release()
            AppState.log("Stopped listening for earbud taps")
        }
        session = null
        silence?.let { try { it.stop(); it.release() } catch (_: Exception) {} }
        silence = null
    }

    private fun playSilence() {
        try {
            val rate = 16000
            val samples = ShortArray(rate / 2)   // 0.5 s of silence
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(samples.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(samples, 0, samples.size)
            track.play()
            silence = track
        } catch (e: Exception) {
            AppState.log("Couldn't claim media buttons: ${e.message}")
        }
    }

    // ---------------------------------------------------- sound & notification

    /** The hang-up countdown: loud enough to hear over the other person talking (Settings). */
    private fun countdownBeep(practice: Boolean, last: Boolean) {
        val stream = if (practice) AudioManager.STREAM_MUSIC else AudioManager.STREAM_VOICE_CALL
        when (settings.countdownLoudness) {
            0 -> beep(if (last) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_BEEP, if (last) 250 else 150, stream, 90)
            else -> {
                // practice too, so you can hear how loud it will be (music volume there)
                if (settings.countdownLoudness == 2) boostVolume(stream)
                // pips cut through speech better than a single soft beep
                beep(if (last) ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD else ToneGenerator.TONE_CDMA_PIP, if (last) 600 else 400, stream, 100)
            }
        }
    }

    private var savedVolume = -1
    private var boostedStream = AudioManager.STREAM_VOICE_CALL
    private val restoreVolume = Runnable {
        if (savedVolume >= 0) {
            try { (getSystemService(AUDIO_SERVICE) as AudioManager).setStreamVolume(boostedStream, savedVolume, 0) } catch (_: Exception) {}
            savedVolume = -1
        }
    }

    /** Volume to full for a moment (in a call the other person gets louder too, briefly). */
    private fun boostVolume(stream: Int) {
        try {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            if (savedVolume < 0 || boostedStream != stream) { restoreVolume.run(); boostedStream = stream; savedVolume = am.getStreamVolume(stream) }
            am.setStreamVolume(stream, am.getStreamMaxVolume(stream), 0)
            main.removeCallbacks(restoreVolume)
            main.postDelayed(restoreVolume, 700)
        } catch (e: Exception) { AppState.detail("Couldn't raise the volume: ${e.message}") }
    }

    private fun beep(type: Int, ms: Int, stream: Int, volume: Int = 90) {
        try {
            tone?.release()
            tone = ToneGenerator(stream, volume).also { it.startTone(type, ms) }
        } catch (e: Exception) {
            AppState.log("Beep failed: ${e.message}")
        }
    }

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "Buds gestures", NotificationManager.IMPORTANCE_LOW)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val toggle = PendingIntent.getService(this, 1,
            Intent(this, GestureService::class.java).setAction(ACTION_TOGGLE_LOCK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val lockLabel = if (AppState.touchLocked == true) "Unlock touch" else "Lock touch"
        return Notification.Builder(this, CHANNEL)
            .addAction(Notification.Action.Builder(null, lockLabel, toggle).build())
            .setContentTitle("Buds gestures active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, buildNotification(text))
    }
}
