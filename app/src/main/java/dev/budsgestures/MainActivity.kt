package dev.budsgestures

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SysSettings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var settings: Settings
    private lateinit var statusText: TextView
    private lateinit var setupText: TextView
    private lateinit var liveText: TextView
    private lateinit var logText: TextView
    private lateinit var startStop: Button
    private lateinit var lockButton: Button
    private val refresh: () -> Unit = { render() }

    private val runtimePermissions: Array<String>
        get() = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.ANSWER_PHONE_CALLS)
        }.toTypedArray()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        val pad = dp(16)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        root.addView(bigTitle("Buds Gestures"))
        statusText = text(); root.addView(statusText)

        root.addView(header("1 · Setup"))
        setupText = text(); root.addView(setupText)
        root.addView(button("Grant Bluetooth, phone & notification permissions") {
            requestPermissions(runtimePermissions, 1)
        })
        root.addView(button("Allow notification access (for calls & music)") {
            startActivity(Intent(SysSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        root.addView(button("Allow Accessibility (to lock the phone & open the assistant)") {
            startActivity(Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        startStop = button("Start") {
            if (AppState.serviceRunning) GestureService.stop(this)
            else if (!hasPermissions()) toast("Grant the permissions first")
            else GestureService.start(this)
            render()
        }
        root.addView(startStop)

        root.addView(header("Touch lock"))
        root.addView(text("Wet hands can trigger the buds' touch controls. Lock them while washing, " +
            "exercising or in the rain – head gestures keep working. Also available from the app's " +
            "notification and as a quick-settings tile (\"Buds touch\": edit your quick settings to add it)."))
        lockButton = button("Lock touch controls") {
            val svc = GestureService.instance
            if (svc == null) toast("Start the service and connect the buds first")
            else if (!svc.toggleTouchpadLock()) toast("Buds not connected")
        }
        root.addView(lockButton)

        root.addView(header("2 · Gestures"))
        root.addView(switch("Test mode – only show detected gestures, don't act", settings.testMode) { settings.testMode = it })
        root.addView(switch("Ringing call: nod once = answer, shake once = decline", settings.callGestures) { settings.callGestures = it })
        root.addView(switch("Music: nod twice = play, shake twice = pause", settings.mediaGestures) { settings.mediaGestures = it })
        root.addView(switch("In a call: tilt head left & hold → beep → nod = hang up", settings.tiltHangUp) { settings.tiltHangUp = it })
        root.addView(text("Sensitivity"))
        root.addView(RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            listOf("Less", "Normal", "More").forEachIndexed { i, label ->
                addView(RadioButton(this@MainActivity).apply { text = label; id = 100 + i; isChecked = settings.sensitivity == i })
            }
            setOnCheckedChangeListener { _, id ->
                settings.sensitivity = id - 100
                GestureService.instance?.applySettings()
            }
        })

        root.addView(header("3 · WhatsApp & app calls: touch controls"))
        root.addView(text("Regular phone calls already work with the Buds' own controls. " +
            "For WhatsApp and other app calls, this app catches the Buds' taps:"))
        root.addView(switch("Double tap = answer / end call", settings.tapControls) {
            settings.tapControls = it
            GestureService.instance?.onCallChanged(AppState.callState, AppState.callApp)
        })
        root.addView(switch("Touch & hold = decline (needs \"Other\" mode below)", settings.holdDeclines) { settings.holdDeclines = it })
        root.addView(text("Touch & hold only reaches this app when it's set to \"Other\" on the buds. " +
            "Note: in \"Other\" mode, touch & hold no longer switches noise control."))
        root.addView(button("Set buds' touch & hold to \"Other\"") { setTouch(true) })
        root.addView(button("Restore touch & hold to noise control") { setTouch(false) })

        root.addView(header("4 · Touch & hold actions (\"Other\" mode)"))
        root.addView(text("A single hold acts about 1 s after the buds register it (the app checks whether " +
            "the other bud is held too). Volume changes 2 steps per hold."))
        root.addView(text("Left bud"))
        root.addView(holdPicker(settings.leftHold) { settings.leftHold = it })
        root.addView(text("Right bud"))
        root.addView(holdPicker(settings.rightHold) { settings.rightHold = it })
        root.addView(switch("Both buds together = lock the phone", settings.bothHoldLocks) { settings.bothHoldLocks = it })

        root.addView(header("Live"))
        liveText = text().apply { typeface = Typeface.MONOSPACE }; root.addView(liveText)
        root.addView(header("Activity"))
        logText = text().apply { typeface = Typeface.MONOSPACE; textSize = 12f }; root.addView(logText)

        root.addView(switch("Start automatically after reboot", settings.startOnBoot) { settings.startOnBoot = it })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() { super.onResume(); AppState.addListener(refresh); render() }
    override fun onPause() { AppState.removeListener(refresh); super.onPause() }
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) = render()

    private fun setTouch(other: Boolean) {
        val svc = GestureService.instance
        if (svc == null) { toast("Start the service and connect the buds first"); return }
        if (svc.setTouchAndHoldOther(other)) toast(if (other) "Touch & hold set to Other" else "Touch & hold set to noise control")
        else toast("Buds not connected")
    }

    private fun hasPermissions() = runtimePermissions
        .filter { it != Manifest.permission.POST_NOTIFICATIONS }
        .all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun render() {
        val notifAccess = CallNotificationListener.isEnabled(this)
        setupText.text = buildString {
            append(if (hasPermissions()) "✓ Permissions granted\n" else "✗ Permissions missing\n")
            append(if (notifAccess) "✓ Notification access on\n" else "✗ Notification access off (needed for calls & music)\n")
            append(if (LockService.isEnabled(this@MainActivity)) "✓ Accessibility on (lock & assistant)"
                   else "✗ Accessibility off (only needed to lock the phone / open the assistant)")
        }
        startStop.text = if (AppState.serviceRunning) "Stop" else "Start"
        lockButton.text = when (AppState.touchLocked) {
            true -> "Unlock touch controls (currently LOCKED)"
            false -> "Lock touch controls"
            null -> "Lock touch controls (buds not connected)"
        }
        statusText.text = buildString {
            append(AppState.connection)
            if (AppState.battery.isNotEmpty() && AppState.serviceRunning) append("\n").append(AppState.battery)
            append("\nCall: ").append(AppState.callState.name.lowercase().replace('_', ' '))
            AppState.callApp?.let { append(" (").append(it).append(")") }
            when (AppState.holdIsOther) {
                true -> append("\nTouch & hold: Other (handled by this app)")
                false -> append("\nTouch & hold: buds' own action")
                null -> {}
            }
            if (settings.testMode) append("  ·  TEST MODE")
        }
        liveText.text = "head tracking  %.1f samples/s\nnod   %+.2f\nturn  %+.2f\ntilt  %+.2f  (left +)".format(
            AppState.samplesPerSec, AppState.nodDev, AppState.shakeDev, AppState.tiltDev)
        logText.text = AppState.logText().ifEmpty { "Nothing yet" }
    }

    // --------------------------------------------------------------- tiny UI helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun bigTitle(s: String) = TextView(this).apply { text = s; textSize = 24f; setTypeface(null, Typeface.BOLD) }
    private fun header(s: String) = TextView(this).apply {
        text = s; textSize = 17f; setTypeface(null, Typeface.BOLD); setPadding(0, dp(20), 0, dp(6))
    }
    private fun text(s: String = "") = TextView(this).apply { text = s; textSize = 14f; setPadding(0, dp(4), 0, dp(4)) }
    private fun button(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    private fun holdPicker(current: HoldAction, onPick: (HoldAction) -> Unit) = RadioGroup(this).apply {
        orientation = RadioGroup.VERTICAL
        HoldAction.entries.forEachIndexed { i, a ->
            addView(RadioButton(this@MainActivity).apply { text = a.label; id = View.generateViewId(); tag = a; isChecked = a == current })
        }
        setOnCheckedChangeListener { group, id -> (group.findViewById<RadioButton>(id)?.tag as? HoldAction)?.let(onPick) }
    }

    @Suppress("DEPRECATION")
    private fun switch(s: String, value: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = s; isChecked = value; setPadding(0, dp(8), 0, dp(8))
        setOnCheckedChangeListener { _, v -> onChange(v); render() }
    }
}
