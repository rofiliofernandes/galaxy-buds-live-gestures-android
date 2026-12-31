package dev.budsgestures

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.view.KeyEvent

/**
 * Watches call notifications (WhatsApp, phone app, …) so we can press their
 * Answer / Decline / Hang up buttons. Notification access also lets us control
 * media players.
 */
class CallNotificationListener : NotificationListenerService() {

    companion object {
        private val REMOTE_MIRRORS = listOf("org.kde.kdeconnect", "com.google.android.projection.gearhead")
        @Volatile var instance: CallNotificationListener? = null
            private set

        fun isEnabled(ctx: Context): Boolean {
            val flat = android.provider.Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: ""
            return flat.contains(ctx.packageName)
        }
    }

    /** Who is calling, from the ringing call's notification (null if unknown). */
    @Volatile var ringingCaller: String? = null
        private set

    private class CallButtons(val pkg: String, val answer: PendingIntent?, val decline: PendingIntent?, val hangUp: PendingIntent?)

    @Volatile private var ringing: CallButtons? = null
    @Volatile private var ongoing: CallButtons? = null
    private var lastSeen = ""

    override fun onListenerConnected() { instance = this; refresh(); startWatching(); wakeGestures() }
    override fun onListenerDisconnected() { stopWatching(); if (instance === this) instance = null }
    override fun onNotificationPosted(sbn: StatusBarNotification) { refresh(); wakeGestures() }

    /** Android keeps this notification reader running even when the rest of the app was put to
     *  sleep (it saw a call while head gestures were off), so use it to start them again. */
    private var lastWakeMs = 0L
    private fun wakeGestures() {
        val ms = android.os.SystemClock.elapsedRealtime()
        if (GestureService.instance != null || ms - lastWakeMs < 30_000) return
        lastWakeMs = ms
        BudsConnectReceiver.startIfBudsConnected(this, "notification reader")
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification) = refresh()

    private fun isCallNotification(n: Notification): Boolean {
        if (n.category == Notification.CATEGORY_CALL) return true
        val template = n.extras?.getString(Notification.EXTRA_TEMPLATE) ?: return false
        return template.contains("CallStyle")
    }

    private fun refresh() {
        val list = try { activeNotifications } catch (e: Exception) { null } ?: return
        var newRinging: CallButtons? = null
        var newCaller: String? = null
        var newOngoing: CallButtons? = null
        val seen = StringBuilder()
        for (sbn in list) {
            val n = sbn.notification ?: continue
            if (!isCallNotification(n)) continue
            val actions = n.actions
            seen.append("${appLabel(sbn.packageName)}: ").append(actions?.joinToString(", ") { "\"${it.title}\"" } ?: "no buttons").append("; ")
            // Android 12's call-style notifications (newer WhatsApp) keep Answer / Decline /
            // Hang up in extras: the visible buttons were just "Decline" and "Video", so a ringing
            // call looked like one already in progress (no nod-to-answer, no announcement).
            val x = n.extras
            val callType = x?.getInt("android.callType", 0) ?: 0      // 1 incoming, 2 ongoing, 3 screening
            @Suppress("DEPRECATION") fun pi(key: String) = x?.getParcelable(key) as? PendingIntent
            var answer: PendingIntent? = pi("android.answerIntent")
            var decline: PendingIntent? = pi("android.declineIntent")
            var hangUp: PendingIntent? = pi("android.hangUpIntent")
            if (callType != 0) seen.append("[call style ${if (callType == 2) "ongoing" else "incoming"}] ")
            if (actions == null && answer == null && decline == null && hangUp == null) continue
            for (a in actions.orEmpty()) when (classifyCallButton(a.title)) {
                CallButton.ANSWER -> if (answer == null) answer = a.actionIntent
                CallButton.DECLINE -> if (decline == null) decline = a.actionIntent
                CallButton.HANG_UP -> if (hangUp == null) hangUp = a.actionIntent
                CallButton.OTHER -> {}
            }
            val incoming = answer != null && callType != 2
            if (incoming) {
                newRinging = CallButtons(sbn.packageName, answer, decline ?: hangUp, null)
                @Suppress("DEPRECATION")
                val person = (x?.getParcelable("android.callPerson") as? android.app.Person)?.name
                newCaller = callerFrom(person ?: x?.getCharSequence(Notification.EXTRA_TITLE),
                    x?.getCharSequence(Notification.EXTRA_TEXT))
            }
            else if (hangUp != null || decline != null) newOngoing = CallButtons(sbn.packageName, null, null, hangUp ?: decline)
        }
        ringing = newRinging
        ringingCaller = newCaller
        ongoing = newOngoing
        // Log the call notifications' buttons whenever they change, so a call app whose
        // buttons we don't recognise shows up in the log.
        val seenText = seen.toString()
        if (seenText != lastSeen) {
            lastSeen = seenText
            if (seenText.isNotEmpty()) AppState.detail("Call notification buttons – $seenText" +
                "recognised: ${listOfNotNull(newRinging?.let { "answer/decline" }, newOngoing?.hangUp?.let { "hang up" }).ifEmpty { listOf("none") }.joinToString()}")
        }
        val state = callState(this)
        val app = (newRinging ?: newOngoing)?.pkg
        if (state != AppState.callState || app != AppState.callApp) {
            AppState.callState = state
            AppState.callApp = app
            GestureService.instance?.onCallChanged(state, app)
            AppState.log("Call state: ${state.name.lowercase().replace('_', ' ')}" +
                ((newRinging ?: newOngoing)?.let { " (${appLabel(it.pkg)})" } ?: ""))
        }
    }

    fun appLabel(pkg: String) = when {
        pkg.contains("whatsapp") -> "WhatsApp"
        isPhoneApp(pkg) -> "Phone"
        else -> appName(pkg)
    }

    /** Current call state, from notifications plus the phone's own call state. */
    fun callState(ctx: Context): CallState {
        if (ringing != null) return CallState.RINGING
        if (ongoing != null) return CallState.IN_CALL
        return when (telephonyState(ctx)) {
            TelephonyManager.CALL_STATE_RINGING -> CallState.RINGING
            TelephonyManager.CALL_STATE_OFFHOOK -> CallState.IN_CALL
            else -> CallState.IDLE
        }
    }

    @SuppressLint("MissingPermission")
    private fun telephonyState(ctx: Context): Int = try {
        if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED)
            TelephonyManager.CALL_STATE_IDLE
        else (ctx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager).callState
    } catch (e: Exception) { TelephonyManager.CALL_STATE_IDLE }

    // ------------------------------------------------------------ calls

    fun answer(): String {
        ringing?.answer?.let { if (fire(it)) return "Answered (${appLabel(ringing!!.pkg)})" }
        return if (telecom { it.acceptRingingCall() }) "Answered (phone)" else "Couldn't answer"
    }

    fun decline(): String {
        ringing?.decline?.let { if (fire(it)) return "Declined (${appLabel(ringing!!.pkg)})" }
        return if (telecom { it.endCall() }) "Declined (phone)" else "Couldn't decline"
    }

    fun hangUp(): String {
        ongoing?.hangUp?.let { if (fire(it)) return "Hung up (${appLabel(ongoing!!.pkg)})" }
        if (ongoing == null && AppState.callApp != null && !isPhoneApp(AppState.callApp))
            AppState.log("No hang-up button found on the ${appLabel(AppState.callApp!!)} call notification")
        return if (telecom { it.endCall() }) "Hung up (phone)" else "Couldn't hang up"
    }

    private fun fire(pi: PendingIntent): Boolean = try {
        if (Build.VERSION.SDK_INT >= 34) {
            val opts = ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                .toBundle()
            pi.send(this, 0, null, null, null, null, opts)
        } else pi.send()
        true
    } catch (e: Exception) {
        AppState.log("Call button failed: ${e.message}")
        false
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun telecom(block: (TelecomManager) -> Unit): Boolean = try {
        if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) false
        else { block(getSystemService(Context.TELECOM_SERVICE) as TelecomManager); true }
    } catch (e: Exception) { false }

    // ------------------------------------------------------------ media

    /** Media sessions on this phone. Sessions that only mirror another device (KDE Connect's
     *  copy of the PC's player, for example) are left out unless nothing else exists, otherwise
     *  a nod would press play on the computer instead of the video on the phone. */
    private fun controllers(): List<MediaController> {
        val all = try {
            (getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager)
                .getActiveSessions(ComponentName(this, CallNotificationListener::class.java))
        } catch (e: Exception) { emptyList() }
        val local = all.filter { c -> REMOTE_MIRRORS.none { c.packageName.startsWith(it) } }
        return local.ifEmpty { all }
    }

    /** For the log: which players the phone sees and their state. */
    fun describeSessions(): String = controllers().joinToString { c ->
        val st = when (c.playbackState?.state) {
            PlaybackState.STATE_PLAYING -> "playing"; PlaybackState.STATE_PAUSED -> "paused"
            PlaybackState.STATE_STOPPED -> "stopped"; else -> "idle"
        }
        "${appLabelForMedia(c)} $st"
    }.ifEmpty { "no players" }

    /** Any music / video app with a player the phone can see. */
    fun hasPlayers(): Boolean = controllers().isNotEmpty()

    /** Each player's state right now (app → PlaybackState), to see what a button press changed. */
    fun sessionStates(): Map<String, Int> = controllers().associate { it.packageName to (it.playbackState?.state ?: PlaybackState.STATE_NONE) }

    /** Pause these apps (one that a tap on the buds started by mistake). */
    fun pausePackages(pkgs: Collection<String>) = controllers()
        .filter { it.packageName in pkgs && it.playbackState?.state == PlaybackState.STATE_PLAYING }
        .forEach { it.transportControls.pause() }

    // Follow the players, to know the moment something starts or stops, whoever did it.
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val watched = mutableListOf<Pair<MediaController, MediaController.Callback>>()
    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { watchPlayers() }

    private fun startWatching() {
        try {
            (getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager)
                .addOnActiveSessionsChangedListener(sessionsChanged, ComponentName(this, CallNotificationListener::class.java), main)
        } catch (e: Exception) { AppState.detail("Can't follow the players: ${e.message}") }
        watchPlayers()
    }

    private fun stopWatching() {
        try { (getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager).removeOnActiveSessionsChangedListener(sessionsChanged) } catch (_: Exception) {}
        watched.forEach { (c, cb) -> c.unregisterCallback(cb) }
        watched.clear()
    }

    private fun watchPlayers() {
        watched.forEach { (c, cb) -> c.unregisterCallback(cb) }
        watched.clear()
        for (c in controllers()) {
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) { GestureService.instance?.onPlaybackChanged() }
            }
            c.registerCallback(cb, main)
            watched += c to cb
        }
        GestureService.instance?.onPlaybackChanged()
    }

    /** Playing, or about to (loading, changing song). */
    fun playingOrLoading(): Boolean = controllers().any {
        when (it.playbackState?.state) {
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING, PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING, PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> true
            else -> false
        }
    }

    /** Pause like a headset button does, for a player that didn't react to being told directly. */
    fun pauseKey() = mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)

    fun isPlaying(): Boolean = controllers().any { it.playbackState?.state == PlaybackState.STATE_PLAYING }

    fun play(): String {
        // The most recently used session that is paused (not stopped/never started) is the one
        // the user was watching or listening to.
        val list = controllers()
        val c = list.filter { it.playbackState?.state == PlaybackState.STATE_PAUSED }
            .maxByOrNull { it.playbackState?.lastPositionUpdateTime ?: 0L } ?: list.firstOrNull()
        if (c != null) { c.transportControls.play(); return "Play (${appLabelForMedia(c)})" }
        mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY); return "Play"
    }

    /** Pauses everything that's playing; returns the apps that were paused. */
    fun pausePlaying(): List<String> = controllers()
        .filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        .map { it.transportControls.pause(); it.packageName }

    /** Resumes the given apps (the ones [pausePlaying] paused), if they're still paused. */
    fun resume(packages: List<String>): List<String> = controllers()
        .filter { it.packageName in packages && it.playbackState?.state != PlaybackState.STATE_PLAYING }
        .map { it.transportControls.play(); appLabelForMedia(it) }

    fun pause(): String {
        val playing = controllers().filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        if (playing.isNotEmpty()) { playing.forEach { it.transportControls.pause() }; return "Pause (${playing.joinToString { appLabelForMedia(it) }})" }
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE); return "Pause"
    }

    private fun appLabelForMedia(c: MediaController) = appName(c.packageName)

    /** The app's name as shown on the phone ("Telegram"), or its package name if that can't be read. */
    private fun appName(pkg: String) = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    private fun mediaKey(code: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }
}
