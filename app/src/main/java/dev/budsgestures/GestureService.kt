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
 *  Music        : nod twice = play, shake once = pause (once or twice, in settings)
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

        /** The connect pop-up is still to be shown for this Bluetooth connection. */
        @Volatile var popupDue = false

        fun start(ctx: Context) = ctx.startForegroundService(Intent(ctx, GestureService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, GestureService::class.java))
    }

    private lateinit var settings: Settings
    lateinit var link: BudsLink
        private set
    private val main = Handler(Looper.getMainLooper())
    private val detector = GestureDetector()
    private val doubleTap = DoubleTapDetector()
    private val sleep = SleepDetector()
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
        if (!BudsConnectReceiver.budsConnectedNow(this)) popupDue = true   // started before the buds connected
        link = BudsLink(this, this)
        link.start()
        AppState.serviceRunning = true
        speaker()   // get the voice ready now, not at the first gesture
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
    private var wasConnected = false
    private var lastSeenTick = 0L
    private val popupRule = PopupRule()
    private val widgetUpdater: () -> Unit = {
        // the moment they went, for "Last connected … ago"
        if (wasConnected && !Buds.connected) settings.connectedNow(AppState.deviceName)
        wasConnected = Buds.connected
        BatteryWidget.update(this)
        val ready = Buds.connected && Buds.batteryL >= 0
        // Once per connection: the settings channel can drop and come back many times (Samsung's own
        // app takes it) while the buds stay connected, and each time showed the pop-up again (31 Dec).
        if (popupDue) { popupDue = false; popupRule.bluetoothGone() }
        if (popupRule.update(ready, Buds.placementL, Buds.placementR) && settings.connectPopup) ConnectPopup.show(this)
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
        // Android said so itself: no need to wait and see, even a quick trip to the case counts
        main.postDelayed({ if (!link.budsOnBluetooth) popupDue = true }, 500)
        main.removeCallbacks(stopIfStillDisconnected)
        main.postDelayed(stopIfStillDisconnected, 20_000)
    }

    enum class PracticeEvent { ANSWERED, DECLINED }

    /** Set by the practice call screen to follow what the gestures did. */
    var practiceListener: ((PracticeEvent, Int) -> Unit)? = null

    /** Pretend a call is ringing or in progress so the gestures can be tried safely. */
    fun startPractice(state: CallState, seconds: Int = 120) {
        AppState.practiceState = state
        updateSensor()
        AppState.practiceUntil = SystemClock.elapsedRealtime() + seconds * 1000L
        AppState.log("Practice: call ringing – nod once to answer or shake once to decline")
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
        detector.shakeSwings = Settings.SHAKE_SWINGS[settings.shakeLevel.coerceIn(0, 4)]
        if (::link.isInitialized) updateSensor()
        axesFor = AppState.deviceName
        detector.setHeadAxes(settings.headAxes(axesFor))
        detector.setUpright(settings.upright(axesFor))
    }

    private var axesFor = ""
    // Practice diagnostics: the biggest movement seen each second, so the log shows how close
    // a nod / shake came to counting.
    private var peakStart = 0L
    private var peakNod = 0.0; private var peakTurn = 0.0; private var peakSamples = 0

    private fun practicePeaks(mode: GestureDetector.Mode) {
        val ms = ms0()
        peakNod = maxOf(peakNod, kotlin.math.abs(detector.nodDeviation))
        peakTurn = maxOf(peakTurn, kotlin.math.abs(detector.shakeDeviation))
        peakSamples++
        if (ms - peakStart >= 1000) {
            if (peakStart != 0L) {
                val (n, t) = settings.thresholds()
                AppState.detail("Practice (${mode.name.lowercase()}): biggest nod %.2f (needs %.2f) · turn %.2f (needs %.2f) · %d samples, axes %s"
                    .format(peakNod, n, peakTurn, t, peakSamples, detector.axesSource))
            }
            peakStart = ms; peakNod = 0.0; peakTurn = 0.0; peakSamples = 0
        }
    }

    private var warnedAxes = false
    private var lastAnswerMs = 0L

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
        val needed = isRecording || calibrationListener != null ||
            AppState.practiceState != null || AppState.gesturesPageVisible ||
            // in a call nothing uses the head any more (tilt to hang up was removed, 23 Dec)
            (settings.gesturesOn && (AppState.callState == CallState.RINGING ||
                (AppState.callState == CallState.IDLE && !sleepingLong && CallNotificationListener.instance?.hasPlayers() != false)))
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

    // ---------------------------------------------------- touch & hold

    /** Older versions switched touch & hold to "Other" during calls: put your own setting back if
     *  one was interrupted. */
    private fun putHoldBack() {
        if (!Buds.connected) return
        val restore = settings.touchToRestore ?: return
        val (l, r) = restore.split(",").map { it.toIntOrNull() ?: BudsProtocol.TOUCH_VOLUME }
        if (link.setTouchOptions(l, r)) {
            settings.touchToRestore = null
            AppState.detail("Touch & hold back to ${Buds.touchLabel(l)}")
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
    // ---------------------------------------------------- low battery
    //
    // A worn bud can switch off with 20–30 % still showing (0BAE's right bud on 13 Dec went
    // 25 → 21 % in 2½ minutes, then off), so say so in good time. Once per bud, again only
    // after it's been charged past the level.

    private val warnedLow = mutableSetOf<String>()

    private fun lowBatteryCheck() {
        val at = settings.lowBatteryWarn
        if (at <= 0 || !Buds.connected || asleepSince != 0L) return   // don't wake you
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

    // ---------------------------------------------------- music starting and stopping

    /** Something is playing right now (kept current by the players themselves). */
    @Volatile private var musicPlaying = false
    private var lastPlayChange = 0L

    /** A player started or stopped, or the list of players changed (main thread). */
    fun onPlaybackChanged() {
        val l = CallNotificationListener.instance
        val playing = l?.isPlaying() == true
        if (playing != musicPlaying) {
            val first = lastPlayChange < tapActedMs     // our own tap taking effect, not something undoing it
            musicPlaying = playing; lastPlayChange = ms0()
            BatteryWidget.update(this)     // its play / pause button
            changeWasOurs = ms0() - pressedMs < 2000 && playing == pressedWant
            if (!first && undoneByLatePress(playing)) return
        }
        val on = l?.playingOrLoading() ?: return
        if (ms0() - lastByYou < 3000 && on == youWanted) {   // you did this: say it this instant
            main.removeCallbacks(sayMusicState); settlingTo = null
            sayMusicState.run()
        } else if (on != settlingTo) {
            // Not you (the phone, the next song): changing song stops and starts for a moment, so let it settle
            settlingTo = on
            main.removeCallbacks(sayMusicState)
            main.postDelayed(sayMusicState, 700)
        }
    }
    private var settlingTo: Boolean? = null
    /** The app's own last press of play or pause, to tell its effect from the buds' own press. */
    private var pressedMs = Long.MIN_VALUE / 2
    private var pressedWant = false
    private var changeWasOurs = false
    /** What your last gesture or tap asked for: playing or paused. */
    private var youWanted = false

    /** When you last paused or started it with your head or a tap: that's said straight away. */
    private var lastByYou = Long.MIN_VALUE / 2
    private var lastCallMs = Long.MIN_VALUE / 2
    private var saidPlaying: Boolean? = null

    private val sayMusicState = Runnable {
        val on = CallNotificationListener.instance?.playingOrLoading() ?: return@Runnable
        // your own gesture is always answered, even the very first one
        val before = saidPlaying ?: if (ms0() - lastByYou < 3000 && on == youWanted) !on else null
        saidPlaying = on
        if (before == null || before == on || !settings.sayMusic) return@Runnable
        val wearing = Buds.placementL == BudsProtocol.Placement.WEARING || Buds.placementR == BudsProtocol.Placement.WEARING
        // not around calls (the phone pauses music for them), and not when it paused because you fell asleep
        if (!wearing || AppState.callState != CallState.IDLE || ms0() - lastCallMs < 4000 || (!on && asleepSince != 0L)) return@Runnable
        speaker().say(if (on) CallAnnouncer.STARTED else CallAnnouncer.PAUSED)
    }

    // ---------------------------------------------------- falling asleep

    /** When it paused because you seemed asleep; 0 once something plays again. */
    @Volatile private var asleepSince = 0L

    /** Ten minutes after that the buds' motion sensor stops too (it would drain them all night). */
    private val sleepingLong get() = asleepSince.let { it != 0L && ms0() - it > 600_000 }

    /** Pause everything once you've hardly moved for a while. */
    private fun sleepCheck(wearing: Boolean) {
        val l = CallNotificationListener.instance
        val playing = l?.isPlaying() == true
        if (playing) asleepSince = 0L
        val minutes = settings.sleepPauseMinutes
        if (l == null || !playing || !wearing || minutes <= 0 || !settings.gesturesOn ||
            AppState.callState != CallState.IDLE || AppState.practising) { sleep.reset(); return }
        if (!sleep.asleep(minutes)) return
        sleep.reset()
        if (settings.testMode) { AppState.log("You seem asleep – would pause (test mode)"); return }
        if (l.pausePlaying().isEmpty()) return
        asleepSince = ms0()
        AppState.log("You seem asleep (hardly moved for $minutes min) → paused")
        updateNotification("Paused – you seemed asleep. Nod twice to play.")
    }

    /** Buds really gone from Bluetooth (not just the settings channel): the next connection is a new one. */
    private var budsGoneSince = 0L
    private fun newConnectionCheck(t: Long) {
        if (link.budsOnBluetooth) { budsGoneSince = 0L; return }
        if (budsGoneSince == 0L) budsGoneSince = t
        else if (t - budsGoneSince >= 3_000) popupDue = true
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
            newConnectionCheck(t)
            if (t - lastSeenTick >= 20_000) {
                lastSeenTick = t
                if (Buds.connected) settings.connectedNow(AppState.deviceName)   // in case the app is stopped before they go
                else BatteryWidget.update(this@GestureService)                    // redraws only when the words change
            }
            wrongBudsCheck(wearing, t)
            onPlaybackChanged()   // in case a player didn't say so
            sleepCheck(wearing)
            if (reason == null) {
                if (saidDown) { AppState.log("Head gestures working again"); updateNotification("Head gestures working") }
                downSince = 0; saidDown = false
                if (AppState.callState == CallState.IDLE && settings.touchToRestore != null) putHoldBack()
                return
            }
            if (downSince == 0L) downSince = t
            if (!saidDown && t - downSince > 8000) {
                saidDown = true
                AppState.log("Head gestures not working – $reason")
                updateNotification("Head gestures not working – $reason")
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
        confirmCall(state)
        if (state == CallState.IN_CALL) lastAnswerMs = 0L   // answered: a nod can answer the next call straight away
        if (state == CallState.RINGING && lastCallState != CallState.RINGING) { ringLogMs = 0L; ringPeakNod = 0.0; ringPeakShake = 0.0; ringSamples = 0 }
        if (state != CallState.IDLE || lastCallState != CallState.IDLE) lastCallMs = ms0()
        lastCallState = state
        stopTapCatcher()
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
        // Starting music takes two nods: one small dip while walking or looking round started it by
        // itself (31 Dec). Asleep too, when your head drops.
        detector.nodCount = if (AppState.gestureCallState() != CallState.IDLE || AppState.practising) null
            else if (musicPlaying) 0      // nothing to start, and a shake's wobble can't get in its way
            else if (settings.nodTwice || asleepSince != 0L) 2 else 1
        detector.ignoreAfterTurn = AppState.gestureCallState() == CallState.IDLE && !AppState.practising
        val g = detector.feed(now(), q[0].toDouble(), q[1].toDouble(), q[2].toDouble(), q[3].toDouble(), mode)
        recordSample(q, g)
        if (detector.drifting) sleep.reset()
        else sleep.feed(now(), q[3].toDouble(), q[0].toDouble(), q[1].toDouble(), q[2].toDouble())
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
                AppState.changed(); lastUiMs = ms0() }
            return
        }
        val ms = SystemClock.elapsedRealtime()
        if (ms - lastUiMs > 200) {
            AppState.nodDev = detector.nodDeviation
            AppState.shakeDev = detector.shakeDeviation
            AppState.changed()
            lastUiMs = ms
        }
        if (AppState.practising) practicePeaks(mode)
        else if (AppState.callState == CallState.RINGING) ringDiagnostics()
        if (g != null) {
            AppState.detail("Detected $g (${mode.name.lowercase()}): nod %+.2f turn %+.2f, axes ${detector.axesSource}".format(
                detector.nodDeviation, detector.shakeDeviation))
            val twice = if (g == GestureDetector.Gesture.NOD) (detector.nodCount ?: 0) == 2 else mode == GestureDetector.Mode.DOUBLE
            main.post { onGesture(g, twice) }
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
    override fun onTouchSignal() { detector.touched(); sleep.reset() }   // touching a bud: awake

    override fun onBudsSettings() { main.post { restoreTouchChoice() } }

    /** Put this pair's touch & hold back to what was chosen for it. */
    private fun restoreTouchChoice() {
        // The buds remember the lock, so a forgotten one left taps dead for good. This version starts unlocked.
        if (!settings.unlockedOnce) {
            if (AppState.touchLocked != true || setTouchpadLock(false)) settings.unlockedOnce = true
        }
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
            sleep.reset()   // changing the volume: awake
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
    /** The buds still report touches while "Lock touch" is on – they must not do anything
     *  (a call was hung up with the touch controls locked). */
    private var lastLockHint = Long.MIN_VALUE / 2
    private fun touchLocked(what: String): Boolean {
        if (AppState.touchLocked != true) return false
        AppState.detail("$what ignored – touch controls are locked")
        // otherwise a locked bud just seems broken (31 Dec)
        if (AppState.callState == CallState.IDLE && ms0() - lastLockHint > 600_000) {   // never talk over a call
            lastLockHint = ms0()
            speaker().say("Touch controls are locked")
            updateNotification("Touch is locked, so taps do nothing. Press Unlock touch.")
        }
        return true
    }

    private fun handleTap(side: String, count: Int) {
        val what = when (count) { 1 -> "Tap"; 2 -> "Double tap"; else -> "Triple tap" }
        if (touchLocked("$what ($side)")) return
        AppState.detail("$what ($side)")
        val state = AppState.callState
        if (count == 1 && state == CallState.IDLE) { tapForShortVideo(); tapForMusic(side) }
        if (count != 2 || state == CallState.IDLE || !settings.doubleTapEnds) return
        val ringing = state == CallState.RINGING
        if (settings.testMode) { AppState.log("Double tap ($side) – would ${if (ringing) "decline" else "hang up"} (test mode)"); return }
        val l = CallNotificationListener.instance
        val res = (if (ringing) l?.decline() else l?.hangUp()) ?: "Couldn't end the call (notification access off)"
        AppState.log("Double tap ($side) → $res")
        updateNotification(res)
    }

    /** A tap pauses or plays. The buds normally press play/pause themselves; when that doesn't
     *  reach the player, do it here. */
    private fun tapForMusic(side: String) {
        val tapped = ms0()
        tapWants = null      // a new tap, not a late echo of the last one
        lastByYou = tapped; youWanted = !musicPlaying
        val budsPressed = lastPlayChange != 0L && !changeWasOurs && tapped - lastPlayChange < 600
        if (budsPressed) youWanted = musicPlaying
        if (settings.testMode || ScreenTapService.instance?.shortVideoAppInFront() != null) return
        if (budsPressed) return      // the buds' own press got there first
        val was = musicPlaying
        main.postDelayed({
            val l = CallNotificationListener.instance ?: return@postDelayed
            if (lastPlayChange >= tapped || AppState.callState != CallState.IDLE || l.isPlaying() != was) return@postDelayed
            if (!was && (!l.hasPlayers() || l.playingOrLoading())) return@postDelayed
            lastByYou = ms0()
            tapWants = !was; tapActedMs = ms0(); pressedMs = ms0(); pressedWant = !was
            AppState.log("Tap ($side) → ${if (was) l.pause() else l.play()}")
        }, 350)
    }

    // If the buds' own press turns up after all, just behind ours, it undoes the tap: do it again.
    private var tapWants: Boolean? = null
    private var tapActedMs = 0L
    private fun undoneByLatePress(playing: Boolean): Boolean {
        val want = tapWants ?: return false
        if (ms0() - tapActedMs > 1000) { tapWants = null; return false }
        if (playing == want || lastPlayChange < tapActedMs) return false
        tapWants = null
        val l = CallNotificationListener.instance ?: return false
        AppState.detail("The buds' own press came late and undid the tap – putting it right")
        lastByYou = ms0(); youWanted = want
        if (want) l.play() else l.pause()
        return true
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

    private fun onGesture(g: GestureDetector.Gesture, twice: Boolean) {
        val state = AppState.gestureCallState()
        val practice = AppState.practising

        val nod = g == GestureDetector.Gesture.NOD
        val name = (if (twice) "Double " else "") + (if (nod) "nod" else "shake")
        val wearing = Buds.placementL == BudsProtocol.Placement.WEARING || Buds.placementR == BudsProtocol.Placement.WEARING
        tapWants = null
        if (!wearing && !practice) { AppState.log("$name ignored – buds not in your ears"); return }
        if (practice) {
            if (state == CallState.RINGING) {
                AppState.log("Practice: $name – would ${if (nod) "answer" else "decline"} ✓")
                beep(ToneGenerator.TONE_PROP_ACK, 150, AudioManager.STREAM_MUSIC)
                endPractice()
                practiceEvent(if (nod) PracticeEvent.ANSWERED else PracticeEvent.DECLINED)
            }
            return
        }
        if (settings.testMode) {
            val playing = CallNotificationListener.instance?.isPlaying() == true
            val would = when (state) {
                CallState.RINGING -> if (nod) "answer" else "decline"
                CallState.IN_CALL -> null
                CallState.IDLE -> when { nod && !playing -> "play"; !nod -> "pause"; else -> null }
            }
            if (would == null) { AppState.detail("$name detected – nothing to do (test mode)"); return }
            AppState.log("$name detected – would $would (test mode)")   // no beep: nothing really happened
            return
        }
        val listener = CallNotificationListener.instance
        if (listener == null) { AppState.log("$name detected, but notification access is off"); return }

        // WhatsApp can take several seconds to connect after Answer – don't press it again
        if (state == CallState.RINGING && SystemClock.elapsedRealtime() - lastAnswerMs < 10_000) {
            AppState.log("$name – already answering, waiting for the call to connect"); return
        }
        if (state == CallState.IDLE && settings.mediaGestures && listener.isPlaying() != nod) { lastByYou = ms0(); youWanted = nod; pressedMs = ms0(); pressedWant = nod }
        val hadPlayers = listener.hasPlayers()
        val wasPlaying = listener.isPlaying()
        val result: String? = when (state) {
            CallState.RINGING -> if (!settings.callGestures) null else if (nod) {
                // only wait for the call to connect if Answer was really pressed; otherwise nodding again must work
                listener.answer().also { if (!it.startsWith("Couldn't")) lastAnswerMs = SystemClock.elapsedRealtime() }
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
        result?.let {
            updateNotification(it)
            if (state == CallState.IDLE) {
                // Music: no beep – over Bluetooth it always came late (26 Dec), and the music
                // starting or stopping already says it worked. Log how long that took.
                if (wasPlaying == nod) { AppState.detail("Nothing was playing – nothing to pause"); return }   // shake with the music already paused
                val started = SystemClock.elapsedRealtime()
                var retried = false
                fun check() {
                    val ms = SystemClock.elapsedRealtime() - started
                    if (listener.isPlaying() == nod) AppState.detail("Music ${if (nod) "started" else "stopped"} after $ms ms")
                    else if (ms < (if (nod) 1500 else 500) || (retried && ms < 2500)) main.postDelayed({ check() }, 50)
                    else if (!nod && !retried) {
                        retried = true
                        AppState.detail("Still playing – pressing pause like a headset button")
                        listener.pauseKey(); main.postDelayed({ check() }, 50)
                    }
                    else AppState.log(if (nod) "Nothing started playing" + (if (!hadPlayers) " (open a music or video app first)" else "")
                        else "Still playing")
                }
                check()
                return
            }
            // Calls: the confirmation tone waits until the call really changed (confirmCall)
            if (!it.startsWith("Couldn't")) {
                confirmAnswer = nod; confirmUntil = SystemClock.elapsedRealtime() + 10_000
                confirmCall(AppState.callState)
            }
        }
    }

    // Pressing Answer or Decline can do nothing (the caller hung up first, the phone refused), so
    // the tone comes only once the call was really answered or stopped ringing.
    private var confirmUntil = 0L
    private var confirmAnswer = false
    private fun confirmCall(state: CallState) {
        if (confirmUntil == 0L) return
        if (SystemClock.elapsedRealtime() > confirmUntil) { confirmUntil = 0L; return }
        if (if (confirmAnswer) state != CallState.IN_CALL else state == CallState.RINGING) return
        confirmUntil = 0L
        beep(if (confirmAnswer) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_PROMPT, 120, AudioManager.STREAM_MUSIC)
    }

    // ---------------------------------------------------- touch & hold ("Other" mode)

    private fun onHold(sideName: String) {
        if (now() - lastWearChange < WEAR_IGNORE_S) {
            AppState.log("Touch & hold ignored (earbud was being adjusted)")
            return
        }
        if (touchLocked("Touch & hold ($sideName)")) return
        AppState.detail("Touch & hold signal from $sideName bud")
        val state = AppState.callState
        if (state == CallState.RINGING && settings.holdDeclines) {
            if (settings.testMode) { AppState.log("Touch & hold ($sideName) – would decline (test mode)"); return }
            val res = CallNotificationListener.instance?.decline() ?: "Couldn't decline (notification access off)"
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
        if (touchLocked("Earbud button")) return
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
