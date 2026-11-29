package dev.budsgestures

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock

/** Foreground service: keeps the Buds connection and acts on gestures. */
class GestureService : Service(), BudsLink.Listener {

    companion object {
        private const val CHANNEL = "buds_gestures"
        private const val NOTIF_ID = 1
        @Volatile var instance: GestureService? = null
            private set

        fun start(ctx: Context) {
            val i = Intent(ctx, GestureService::class.java)
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, GestureService::class.java))
    }

    private lateinit var settings: Settings
    private lateinit var link: BudsLink
    private val main = Handler(Looper.getMainLooper())
    private val detector = GestureDetector()
    private val hangup = HangupConfirmer()
    private var tone: ToneGenerator? = null
    private var lastUiMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        createChannel()
        val notif = buildNotification("Starting…")
        startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        applySettings()
        link = BudsLink(this, this)
        link.start()
        AppState.serviceRunning = true
        AppState.log("Gesture service started")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        link.stop()
        tone?.release()
        instance = null
        AppState.serviceRunning = false
        AppState.connection = "Not running"
        AppState.log("Gesture service stopped")
        super.onDestroy()
    }

    fun applySettings() {
        val (n, s) = settings.thresholds()
        detector.setThresholds(n, s)
    }

    fun setTouchAndHoldOther(enable: Boolean): Boolean = link.setTouchAndHoldOther(enable)

    private fun now() = SystemClock.elapsedRealtime() / 1000.0

    private fun callState(): CallState = CallNotificationListener.instance?.callState(this) ?: CallState.IDLE

    // ---------------------------------------------------- BudsLink events (background thread)

    override fun onQuaternion(q: FloatArray) {
        val (roll, pitch) = BudsProtocol.rollPitch(q)
        val g = detector.feed(now(), roll, pitch)
        val ms = SystemClock.elapsedRealtime()
        if (ms - lastUiMs > 200) {
            AppState.nodDev = detector.nodDeviation
            AppState.shakeDev = detector.shakeDeviation
            AppState.changed()
            lastUiMs = ms
        }
        if (g != null) main.post { onGesture(g) }
    }

    override fun onWearChanged() {
        main.post { hangup.wearChanged(now()) }
    }

    override fun onTouchAndHold(side: String) {
        main.post { onHold(side) }
    }

    // ---------------------------------------------------- actions (main thread)

    private fun onGesture(g: GestureDetector.Gesture) {
        val name = if (g == GestureDetector.Gesture.NOD) "Double nod" else "Double shake"
        val listener = CallNotificationListener.instance
        val state = callState()

        if (settings.testMode) {
            AppState.log("$name detected (test mode, no action) · call state: ${state.name.lowercase()}")
            beep(ToneGenerator.TONE_PROP_ACK, 150, AudioManager.STREAM_MUSIC)
            return
        }
        if (listener == null) {
            AppState.log("$name detected, but notification access is off")
            return
        }
        val result: String? = when (state) {
            CallState.RINGING -> if (!settings.callGestures) null
                else if (g == GestureDetector.Gesture.NOD) listener.answer() else listener.decline()
            CallState.IN_CALL -> null   // head gestures are off during calls (nodding while talking is normal)
            CallState.IDLE -> if (!settings.mediaGestures) null
                else if (g == GestureDetector.Gesture.NOD) {
                    if (listener.isPlaying()) null else listener.play()
                } else {
                    if (listener.isPlaying()) listener.pause() else null
                }
        }
        AppState.log("$name → ${result ?: "ignored"}")
        result?.let { updateNotification(it) }
    }

    private fun onHold(side: String) {
        val state = callState()
        if (!settings.holdToHangUp || state != CallState.IN_CALL) {
            AppState.log("Touch & hold ($side) – no call in progress, ignored")
            return
        }
        when (hangup.hold(now())) {
            HangupConfirmer.Result.IGNORED ->
                AppState.log("Touch & hold ignored (earbud was being adjusted)")
            HangupConfirmer.Result.ASK -> {
                AppState.log("Touch & hold – hold again within 3 s to hang up")
                beep(ToneGenerator.TONE_PROP_BEEP2, 250, AudioManager.STREAM_VOICE_CALL)
            }
            HangupConfirmer.Result.HANG_UP -> {
                if (settings.testMode) {
                    AppState.log("Hang up confirmed (test mode, call kept)")
                } else {
                    val r = CallNotificationListener.instance?.hangUp() ?: "Couldn't hang up (notification access off)"
                    AppState.log(r)
                    updateNotification(r)
                }
            }
        }
    }

    private fun beep(type: Int, ms: Int, stream: Int) {
        try {
            tone?.release()
            tone = ToneGenerator(stream, 90).also { it.startTone(type, ms) }
        } catch (e: Exception) {
            AppState.log("Beep failed: ${e.message}")
        }
    }

    // ---------------------------------------------------- notification

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "Buds gestures", NotificationManager.IMPORTANCE_LOW)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL).setContentTitle("Buds gestures active")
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
