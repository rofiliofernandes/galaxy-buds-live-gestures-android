package dev.budsgestures

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** One UI–style screen: dark background, rounded cards, grouped rows. Built in code (no extra libraries). */
class MainActivity : Activity() {

    private object C {
        val BG = Color.parseColor("#000000")
        val CARD = Color.parseColor("#17171A")
        val DIVIDER = Color.parseColor("#2A2A2E")
        val TEXT = Color.parseColor("#FAFAFA")
        val SUB = Color.parseColor("#9A9AA0")
        val ACCENT = Color.parseColor("#3E91FF")
        val GREEN = Color.parseColor("#34C759")
        val AMBER = Color.parseColor("#FF9F0A")
        val RED = Color.parseColor("#FF453A")
        val PILL = Color.parseColor("#26262B")
    }

    private lateinit var settings: Settings
    private val refresh: () -> Unit = { render() }

    // Views updated by render()
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
    private lateinit var batteryRow: LinearLayout
    private lateinit var battL: TextView
    private lateinit var battR: TextView
    private lateinit var battCase: TextView
    private lateinit var chips: TextView
    private lateinit var startButton: TextView
    private lateinit var setupCard: LinearLayout
    private lateinit var setupPerm: View
    private lateinit var setupNotif: View
    private lateinit var setupAccess: View
    private lateinit var lockTitle: TextView
    private lateinit var lockSub: TextView
    private lateinit var holdModeSub: TextView
    private lateinit var leftValue: TextView
    private lateinit var rightValue: TextView
    private lateinit var sensitivityRow: LinearLayout
    private lateinit var liveText: TextView
    private lateinit var logText: TextView

    private val runtimePermissions: Array<String>
        get() = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.ANSWER_PHONE_CALLS)
        }.toTypedArray()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppState.init(this)
        settings = Settings(this)
        window.statusBarColor = C.BG
        window.navigationBarColor = C.BG
        actionBar?.hide()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(56), dp(16), dp(40))
        }

        // Big One UI-style title
        root.addView(text("Buds Gestures", 34f, C.TEXT, bold = true).apply { setPadding(dp(8), dp(24), 0, dp(4)) })
        root.addView(text("Head & touch controls for Galaxy Buds Live", 14f, C.SUB).apply { setPadding(dp(8), 0, 0, dp(28)) })

        root.addView(statusCard())
        root.addView(setupSection())

        root.addView(sectionLabel("Head gestures"))
        root.addView(card(
            switchRow("Test mode", "Only list detected gestures – nothing is answered, paused or locked", settings.testMode) { settings.testMode = it },
            switchRow("Ringing call", "Nod once to answer · shake once to decline", settings.callGestures) { settings.callGestures = it },
            switchRow("In a call", "Tilt head left & hold → beep → nod to hang up", settings.tiltHangUp) { settings.tiltHangUp = it },
            switchRow("Music", "Nod twice to play · shake twice to pause", settings.mediaGestures) { settings.mediaGestures = it },
            sensitivityPicker(),
        ))

        root.addView(sectionLabel("Touch controls"))
        root.addView(card(
            switchRow("Double tap in app calls", "Answer or end WhatsApp & other app calls", settings.tapControls) {
                settings.tapControls = it
                GestureService.instance?.onCallChanged(AppState.callState, AppState.callApp)
            },
            switchRow("Touch & hold declines", "Decline a ringing WhatsApp / app call", settings.holdDeclines) { settings.holdDeclines = it },
            holdPickerRow("Touch & hold – left bud", true),
            holdPickerRow("Touch & hold – right bud", false),
            switchRow("Hold both buds", "Lock the phone", settings.bothHoldLocks) { settings.bothHoldLocks = it },
            actionRow("Touch & hold mode", "Set to \"Other\" so this app gets your holds") { pickHoldMode() }
                .also { holdModeSub = it.findViewWithTag("sub") },
        ))

        root.addView(sectionLabel("Touch lock"))
        root.addView(card(
            actionRow("Lock touch controls", "For wet hands, washing or rain – head gestures keep working") {
                val svc = GestureService.instance
                if (svc == null) toast("Start the app and connect your buds first")
                else if (!svc.toggleTouchpadLock()) toast("Buds not connected")
            }.also {
                lockTitle = it.findViewWithTag("title")
                lockSub = it.findViewWithTag("sub")
            },
        ))

        root.addView(sectionLabel("General"))
        root.addView(card(
            switchRow("Start after reboot", "Run automatically when the phone starts", settings.startOnBoot) { settings.startOnBoot = it },
        ))

        root.addView(sectionLabel("Live"))
        liveText = text("", 13f, C.SUB).apply { typeface = Typeface.MONOSPACE }
        root.addView(card(padded(liveText)))

        root.addView(sectionLabel("Activity"))
        logText = text("", 12f, C.SUB).apply { typeface = Typeface.MONOSPACE }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
            addView(text("Open full log", 14f, C.ACCENT, bold = true).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(10)); background = rounded(C.PILL, 18)
                setOnClickListener { startActivity(Intent(this@MainActivity, LogActivity::class.java)) }
            }, weighted())
            addView(text("Copy", 14f, C.TEXT, bold = true).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(10)); background = rounded(C.PILL, 18)
                setOnClickListener { LogActivity.copyToClipboard(this@MainActivity, LogActivity.exportText(this@MainActivity, true)) }
            }, weighted().apply { leftMargin = dp(8) })
        }
        root.addView(card(padded(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(logText); addView(actions)
        })))

        setContentView(ScrollView(this).apply {
            setBackgroundColor(C.BG)
            isVerticalScrollBarEnabled = false
            addView(root)
        })
    }

    override fun onResume() { super.onResume(); AppState.addListener(refresh); render() }
    override fun onPause() { AppState.removeListener(refresh); super.onPause() }
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) = render()

    // ------------------------------------------------------------------ sections

    private fun statusCard(): View {
        statusDot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(C.SUB) }
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) }
        }
        statusTitle = text("", 20f, C.TEXT, bold = true)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(statusDot); addView(statusTitle)
        }
        statusSub = text("", 14f, C.SUB).apply { setPadding(0, dp(4), 0, 0) }

        battL = batteryPill(); battR = batteryPill(); battCase = batteryPill()
        batteryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
            addView(battL, weighted()); addView(gap()); addView(battR, weighted()); addView(gap()); addView(battCase, weighted())
        }
        chips = text("", 13f, C.SUB).apply { setPadding(0, dp(14), 0, 0) }

        startButton = text("", 16f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(18) }
            setOnClickListener {
                if (AppState.serviceRunning) GestureService.stop(this@MainActivity)
                else if (!hasPermissions()) toast("Finish the setup steps first")
                else GestureService.start(this@MainActivity)
                render()
            }
        }

        return card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(22), dp(22), dp(22))
            addView(head); addView(statusSub); addView(batteryRow); addView(chips); addView(startButton)
        })
    }

    private fun setupSection(): View {
        setupPerm = actionRow("Allow permissions", "Bluetooth, phone and notifications") { requestPermissions(runtimePermissions, 1) }
        setupNotif = actionRow("Allow notification access", "Needed to answer, decline and hang up calls, and control music") {
            startActivity(Intent(SysSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        setupAccess = actionRow("Allow Accessibility (optional)", "Only to lock the phone and open the assistant") {
            startActivity(Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        setupCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionLabel("Finish setup"))
            addView(card(setupPerm, setupNotif, setupAccess))
        }
        return setupCard
    }

    private fun sensitivityPicker(): View {
        sensitivityRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Less", "Normal", "More").forEachIndexed { i, label ->
            sensitivityRow.addView(text(label, 14f, C.TEXT, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(9), 0, dp(9))
                tag = i
                setOnClickListener {
                    settings.sensitivity = i
                    GestureService.instance?.applySettings()
                    render()
                }
            }, weighted().apply { if (i > 0) leftMargin = dp(6) })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(18))
            addView(text("Sensitivity", 17f, C.TEXT))
            addView(text("How big a nod or shake must be", 13f, C.SUB).apply { setPadding(0, dp(2), 0, dp(12)) })
            addView(sensitivityRow)
        }
    }

    private fun holdPickerRow(title: String, left: Boolean): View {
        val row = actionRow(title, "") {
            val current = if (left) settings.leftHold else settings.rightHold
            val actions = HoldAction.entries
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setSingleChoiceItems(actions.map { it.label }.toTypedArray(), actions.indexOf(current)) { d, which ->
                    if (left) settings.leftHold = actions[which] else settings.rightHold = actions[which]
                    d.dismiss(); render()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        val value = row.findViewWithTag<TextView>("sub")
        if (left) leftValue = value else rightValue = value
        return row
    }

    private fun pickHoldMode() {
        val svc = GestureService.instance ?: run { toast("Start the app and connect your buds first"); return }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Touch & hold on the buds")
            .setItems(arrayOf("Other – handled by this app (recommended)", "Noise control – buds' own action")) { _, which ->
                val ok = svc.setTouchAndHoldOther(which == 0)
                toast(if (!ok) "Buds not connected" else if (which == 0) "Touch & hold set to Other" else "Touch & hold set to noise control")
            }
            .show()
    }

    // ------------------------------------------------------------------ render

    private fun hasPermissions() = runtimePermissions
        .filter { it != Manifest.permission.POST_NOTIFICATIONS }
        .all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun render() {
        val running = AppState.serviceRunning
        val connected = running && AppState.connection.startsWith("Connected")
        val conn = AppState.connection

        (statusDot.background as GradientDrawable).setColor(when {
            connected -> C.GREEN
            running && (conn.contains("Can't") || conn.contains("error")) -> C.RED
            running -> C.AMBER
            else -> C.SUB
        })
        statusTitle.text = when {
            connected -> AppState.deviceName.ifEmpty { "Galaxy Buds" }
            running -> "Not connected"
            else -> "Stopped"
        }
        statusSub.text = when {
            connected -> "Connected · " + callLabel()
            running -> conn
            else -> "Tap Start to begin"
        }

        val batt = parseBattery(AppState.battery)
        batteryRow.visibility = if (connected && batt != null) View.VISIBLE else View.GONE
        if (batt != null) {
            battL.text = "L\n${batt[0]}%"; battR.text = "R\n${batt[1]}%"; battCase.text = "Case\n${batt[2]}%"
        }

        chips.text = buildList {
            if (settings.testMode) add("● Test mode")
            if (connected && AppState.touchLocked == true) add("● Touch locked")
            if (connected && AppState.samplesPerSec > 0) add("Head tracking on")
        }.joinToString("   ")
        chips.visibility = if (chips.text.isEmpty()) View.GONE else View.VISIBLE

        startButton.text = if (running) "Stop" else "Start"
        startButton.background = rounded(if (running) C.PILL else C.ACCENT, 28)

        // Setup rows disappear once done
        val permOk = hasPermissions()
        val notifOk = CallNotificationListener.isEnabled(this)
        val accessOk = LockService.isEnabled(this)
        setupPerm.visibility = if (permOk) View.GONE else View.VISIBLE
        setupNotif.visibility = if (notifOk) View.GONE else View.VISIBLE
        setupAccess.visibility = if (accessOk) View.GONE else View.VISIBLE
        setupCard.visibility = if (permOk && notifOk && accessOk) View.GONE else View.VISIBLE

        leftValue.text = settings.leftHold.label
        rightValue.text = settings.rightHold.label
        holdModeSub.text = when (AppState.holdIsOther) {
            true -> "Other – handled by this app"
            false -> "Buds' own action – tap to change to Other"
            null -> "Set to \"Other\" so this app gets your holds"
        }
        lockTitle.text = if (AppState.touchLocked == true) "Unlock touch controls" else "Lock touch controls"
        lockSub.text = when (AppState.touchLocked) {
            true -> "Touch is locked – head gestures still work"
            false -> "For wet hands, washing or rain – head gestures keep working"
            null -> "Available when your buds are connected"
        }

        for (i in 0 until sensitivityRow.childCount) {
            val v = sensitivityRow.getChildAt(i) as TextView
            val on = v.tag == settings.sensitivity
            v.background = rounded(if (on) C.ACCENT else C.PILL, 18)
            v.setTextColor(if (on) Color.WHITE else C.TEXT)
        }

        liveText.text = "Head tracking  %.1f/s\nNod   %+.2f\nTurn  %+.2f\nTilt  %+.2f".format(
            AppState.samplesPerSec, AppState.nodDev, AppState.shakeDev, AppState.tiltDev)

        val lines = AppState.logLines(includeDetails = false, limit = 6)
        logText.text = if (lines.isEmpty()) "Nothing yet" else lines.joinToString("\n")
    }

    private fun callLabel(): String {
        val app = AppState.callApp?.let { if (it.contains("whatsapp")) " (WhatsApp)" else "" } ?: ""
        return when (AppState.callState) {
            CallState.IDLE -> "No call"
            CallState.RINGING -> "Call ringing$app"
            CallState.IN_CALL -> "In a call$app"
        }
    }

    private fun parseBattery(s: String): List<Int>? {
        val nums = Regex("(\\d+)%").findAll(s).map { it.groupValues[1].toInt() }.toList()
        return if (nums.size >= 3) nums else null
    }

    // ------------------------------------------------------------------ building blocks

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun sectionLabel(s: String) = text(s, 14f, C.SUB, bold = true).apply { setPadding(dp(22), dp(26), 0, dp(10)) }

    private fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    private fun gap() = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) }

    private fun batteryPill() = text("", 15f, C.TEXT, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(0, dp(10), 0, dp(10))
        background = rounded(C.PILL, 16)
    }

    private fun padded(v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(16))
        addView(v)
    }

    /** A rounded card holding rows, with thin dividers between visible rows. */
    private fun card(vararg rows: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(C.CARD, 26)
        clipToOutline = true
        rows.forEachIndexed { i, r ->
            if (i > 0) addView(View(this@MainActivity).apply {
                setBackgroundColor(C.DIVIDER)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    leftMargin = dp(20); rightMargin = dp(20)
                }
            })
            addView(r)
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun rowTexts(title: String, sub: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(title, 17f, C.TEXT).apply { tag = "title" })
        addView(text(sub, 13f, C.SUB).apply { tag = "sub"; setPadding(0, dp(2), 0, 0) })
    }

    private fun actionRow(title: String, sub: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(16))
        addView(rowTexts(title, sub), weighted())
        addView(text("›", 22f, C.SUB))
        isClickable = true
        background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(C.DIVIDER), null, null)
        setOnClickListener { onClick() }
    }

    @Suppress("DEPRECATION")
    private fun switchRow(title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit): View {
        val sw = Switch(this).apply {
            isChecked = value
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.WHITE, Color.parseColor("#D0D0D5")))
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(C.ACCENT, Color.parseColor("#48484E")))
            setOnCheckedChangeListener { _, v -> onChange(v); render() }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(16), dp(16))
            addView(rowTexts(title, sub), weighted().apply { rightMargin = dp(12) })
            addView(sw)
            setOnClickListener { sw.toggle() }
        }
    }
}
