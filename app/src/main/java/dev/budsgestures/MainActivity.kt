package dev.budsgestures

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Home screen: status, quick toggles and the feature menu. */
class MainActivity : Activity() {

    private lateinit var ui: Ui
    private lateinit var settings: Settings
    private val refresh: () -> Unit = { ui.refresh() }

    private val runtimePermissions: Array<String>
        get() = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.ANSWER_PHONE_CALLS)
        }.toTypedArray()

    /** Optional: the ringing number (call log) and the name saved for it (contacts). */
    private val callerPermissions = arrayOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS)
    private fun hasCallerPermissions() = callerPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun hasPermissions() = runtimePermissions
        .filter { it != Manifest.permission.POST_NOTIFICATIONS }
        .all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private val connected get() = AppState.serviceRunning && Buds.connected

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppState.init(this)
        settings = Settings(this)
        ui = Ui(this)
        val root = ui.screen("Galaxy Buds", "Head & touch controls for Galaxy Buds Live")

        root.addView(statusCard())
        root.addView(setupSection())

        // Quick toggles
        root.addView(ui.sectionLabel("Quick settings"))
        root.addView(ui.card(
            ui.switchRow("Head gestures", "Nod to answer, shake to decline or pause, nod twice to play", get = { settings.gesturesOn }) {
                settings.gesturesOn = it
                GestureService.instance?.updateSensor()   // off = the buds' sensor stops too (battery)
                AppState.log(if (it) "Head gestures turned on" else "Head gestures turned off")
            },
            ui.switchRow("Connect pop-up", "Battery card when your buds connect", get = { settings.connectPopup }) { settings.connectPopup = it },
            ui.switchRow("Noise cancelling", null, get = { Buds.anc }, enabled = { connected }) { on ->
                GestureService.instance?.link?.setAnc(on)
            },
            ui.switchRow("Lock touch controls", "For wet hands – head gestures keep working",
                get = { AppState.touchLocked == true }, enabled = { connected }) { on -> GestureService.instance?.setTouchpadLock(on) },
            ui.switchRow("Test mode", "For trying things out: gestures are only listed in the log – calls aren't answered or declined",
                get = { settings.testMode }) { settings.testMode = it },
        ))

        // Feature menu
        root.addView(ui.sectionLabel("Earbuds"))
        root.addView(ui.card(
            ui.actionRow("Noise control", sub = { if (Buds.anc) "Noise cancelling on" else "Noise cancelling off" }) { PageActivity.open(this, PageActivity.Page.NOISE) },
            ui.actionRow("Equalizer", sub = { BudsProtocol.EQ_PRESETS.getOrElse(Buds.equalizer) { "–" } }) { PageActivity.open(this, PageActivity.Page.EQUALIZER) },
            ui.actionRow("Battery history", staticSub = "Levels over time and how fast each bud drains") { PageActivity.open(this, PageActivity.Page.BATTERY) },
            ui.actionRow("Find my earbuds", staticSub = "Play a sound to find them") { PageActivity.open(this, PageActivity.Page.FIND) },
            ui.actionRow("Touch controls", sub = { "Hold: left ${shortTouch(Buds.touchL)} · right ${shortTouch(Buds.touchR)}" }) { PageActivity.open(this, PageActivity.Page.TOUCH) },
            ui.actionRow("Head gestures", staticSub = "Answer, decline and control music by moving your head") { PageActivity.open(this, PageActivity.Page.GESTURES) },
            ui.actionRow("Advanced", staticSub = "Connect automatically, seamless connection, call path") { PageActivity.open(this, PageActivity.Page.ADVANCED) },
            ui.actionRow("About & system", staticSub = "Firmware, self test, pairing mode, factory reset") { PageActivity.open(this, PageActivity.Page.SYSTEM) },
        ))

        // Recent activity
        root.addView(ui.sectionLabel("Recent activity"))
        val log = ui.text("", 12f, Ui.C.SUB).apply { typeface = android.graphics.Typeface.MONOSPACE }
        ui.bind {
            val lines = AppState.logLines(includeDetails = false, limit = 4)
            log.text = if (lines.isEmpty()) "Nothing yet" else lines.joinToString("\n")
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ui.dp(14), 0, 0)
            addView(pill("Open full log", Ui.C.ACCENT) { startActivity(Intent(this@MainActivity, LogActivity::class.java)) }, ui.weighted())
            addView(pill("Copy", Ui.C.TEXT) { LogActivity.copyToClipboard(this@MainActivity, LogActivity.exportText(this@MainActivity, true)) },
                ui.weighted().apply { leftMargin = ui.dp(8) })
        }
        root.addView(ui.card(ui.padded(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; addView(log); addView(buttons)
        })))
    }

    override fun onResume() {
        super.onResume(); AppState.homeVisible = true; AppState.addListener(refresh); ui.refresh()
        if (Buds.connected) GestureService.instance?.link?.requestBatteryDetails()
        else if (hasPermissions()) BudsConnectReceiver.startIfBudsConnected(this, "app opened")
    }
    override fun onPause() { AppState.homeVisible = false; AppState.removeListener(refresh); super.onPause() }
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        // Android stops asking after it has been refused, so say where to find it
        if (code == 2 && !hasCallerPermissions())
            ui.toast("To hear names: phone Settings → Apps → Galaxy Buds → Permissions → allow Call logs and Contacts")
        ui.refresh()
    }

    private fun shortTouch(v: Int) = when (v) {
        BudsProtocol.TOUCH_OTHER_L, BudsProtocol.TOUCH_OTHER_R -> "app action"
        1 -> "assistant"; 2 -> "noise cancelling"; 3 -> "volume"; 4 -> "Spotify"; else -> "–"
    }

    private fun pill(label: String, color: Int, onClick: () -> Unit) = ui.text(label, 14f, color, bold = true).apply {
        gravity = Gravity.CENTER; setPadding(0, ui.dp(10), 0, ui.dp(10)); background = ui.rounded(Ui.C.PILL, 18)
        setOnClickListener { onClick() }
    }

    // ------------------------------------------------------------------ status card

    private fun statusCard(): View {
        val dot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.C.SUB) }
            layoutParams = LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)).apply { rightMargin = ui.dp(10) }
        }
        val title = ui.text("", 20f, Ui.C.TEXT, bold = true)
        val sub = ui.text("", 14f, Ui.C.SUB).apply { setPadding(0, ui.dp(4), 0, 0) }

        // Earbuds row, like Galaxy Buds Client's home card: info – left bud – right bud – info, case below
        val budL = BudImages.view(this, right = false, heightDp = 96); val budR = BudImages.view(this, right = true, heightDp = 96)
        fun info(alignRight: Boolean) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (alignRight) Gravity.END else Gravity.START
        }
        val infoL = info(true); val infoR = info(false)
        val pctL = ui.text("", 22f, Ui.C.TEXT, bold = true); val detL = ui.text("", 12f, Ui.C.SUB).apply { gravity = Gravity.END }
        val pctR = ui.text("", 22f, Ui.C.TEXT, bold = true); val detR = ui.text("", 12f, Ui.C.SUB)
        // one line, shrinking a little if needed ("100" and "%" were wrapping onto two lines)
        for (p in listOf(pctL, pctR)) {
            p.maxLines = 1
            p.setAutoSizeTextTypeUniformWithConfiguration(14, 22, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        pctL.gravity = Gravity.END
        val fill = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT) }
        infoL.addView(pctL, fill()); infoL.addView(detL); infoR.addView(pctR, fill()); infoR.addView(detR)
        val budsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ui.dp(18), 0, 0)
            addView(infoL, ui.weighted())
            addView(budL, (budL.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = ui.dp(12) })
            addView(budR, (budR.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = ui.dp(10); rightMargin = ui.dp(12) })
            addView(infoR, ui.weighted())
        }
        val caseLabel = ui.text("Case", 12f, Ui.C.SUB).apply { gravity = Gravity.CENTER }
        val caseValue = ui.text("", 15f, Ui.C.TEXT, bold = true).apply { gravity = Gravity.CENTER }
        val caseBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, ui.dp(8), 0, 0)
            addView(caseLabel); addView(caseValue)
        }
        val batteries = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(budsRow); addView(caseBox)
        }
        val chips = ui.text("", 13f, Ui.C.SUB).apply { setPadding(0, ui.dp(14), 0, 0) }
        val start = ui.bigButton(label = { if (AppState.serviceRunning) "Stop" else "Start" }, primary = { !AppState.serviceRunning }) {
            if (AppState.serviceRunning) {
                Settings(this).userStopped = true
                AppState.log("Stopped – head gestures stay off until you press Start or reconnect your buds")
                GestureService.stop(this)
            }
            else if (!hasPermissions()) ui.toast("Finish the setup steps first")
            else { Settings(this).userStopped = false; GestureService.start(this) }
        }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(18) }

        ui.bind {
            val running = AppState.serviceRunning
            val conn = AppState.connection
            (dot.background as GradientDrawable).setColor(when {
                connected -> Ui.C.GREEN
                running && (conn.contains("Can't") || conn.contains("error")) -> Ui.C.RED
                running -> Ui.C.AMBER
                else -> Ui.C.SUB
            })
            title.text = when { connected -> AppState.deviceName.ifEmpty { "Galaxy Buds" }; running -> "Not connected"; else -> "Stopped" }
            sub.text = when { connected -> "Connected · " + callLabel(); running -> conn; else -> "Tap Start to begin" }

            batteries.visibility = if (connected && Buds.batteryL >= 0) View.VISIBLE else View.GONE
            val d = Buds.details
            pctL.text = "${Buds.batteryL}%"; pctR.text = "${Buds.batteryR}%"
            fun details(v: Double?, t: Double?, place: BudsProtocol.Placement) = buildString {
                if (v != null && t != null) append("%.2f V\n%.1f °C\n".format(v, t))
                append(place.label)
            }
            detL.text = details(d?.voltL, d?.tempL, Buds.placementL)
            detR.text = details(d?.voltR, d?.tempR, Buds.placementR)
            BudImages.show(budL, right = false, active = Buds.placementL != BudsProtocol.Placement.DISCONNECTED)
            BudImages.show(budR, right = true, active = Buds.placementR != BudsProtocol.Placement.DISCONNECTED)
            val c = Buds.caseBattery
            caseValue.text = when {
                Buds.caseAvailableNow && c != null -> "$c%"
                c != null -> "$c%  ·  ${ago(Buds.caseUpdatedAt).lowercase()}"
                else -> "– (put a bud in the case, lid open)"
            }

            chips.text = buildList {
                if (settings.testMode) add("● Test mode")
                if (connected && AppState.touchLocked == true) add("● Touch locked")
                if (connected && AppState.samplesPerSec > 0) add("Head tracking on")
            }.joinToString("   ")
            chips.visibility = if (chips.text.isEmpty()) View.GONE else View.VISIBLE
        }

        return ui.card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(22), ui.dp(22), ui.dp(22), ui.dp(22))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(dot); addView(title)
            })
            addView(sub); addView(batteries); addView(chips); addView(start)
        })
    }


    private fun ago(t: Long): String {
        val m = (System.currentTimeMillis() - t) / 60000
        return when { t == 0L -> ""; m < 1 -> "Just now"; m < 60 -> "${m} min ago"; m < 1440 -> "${m / 60} h ago"; else -> "${m / 1440} d ago" }
    }

    private fun callLabel(): String {
        val app = AppState.callApp?.let { if (it.contains("whatsapp")) " (WhatsApp)" else "" } ?: ""
        return when (AppState.callState) {
            CallState.IDLE -> "No call"
            CallState.RINGING -> "Call ringing$app"
            CallState.IN_CALL -> "In a call$app"
        }
    }

    // ------------------------------------------------------------------ setup

    private fun setupSection(): View {
        val perm = ui.actionRow("Allow permissions", staticSub = "Bluetooth, phone and notifications") { requestPermissions(runtimePermissions, 1) }
        val notif = ui.actionRow("Allow notification access", staticSub = "Needed to answer, decline and hang up calls, and control music") {
            startActivity(Intent(SysSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        val names = ui.actionRow("Allow callers' names", staticSub = "Call log and contacts, so your buds say \"Call from Mum\". " +
            "Not wanted? Turn off \"Say who's calling\" in Head gestures.") { requestPermissions(callerPermissions, 2) }
        val battery = ui.actionRow("Allow running in the background", staticSub = "So the app can start by itself when your buds connect") {
            @android.annotation.SuppressLint("BatteryLife")
            val i = Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName"))
            try { startActivity(i) } catch (_: Exception) { startActivity(Intent(SysSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
        val overlay = ui.actionRow("Allow the connect pop-up", staticSub = "\"Display over other apps\" – for the card that slides up when your buds connect") {
            startActivity(Intent(SysSettings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.sectionLabel("Finish setup"))
            addView(ui.card(perm, notif, names, battery, overlay))
        }
        ui.bind {
            val p = hasPermissions(); val n = CallNotificationListener.isEnabled(this); 
            val b = (getSystemService(POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(packageName)
            perm.visibility = if (p) View.GONE else View.VISIBLE
            notif.visibility = if (n) View.GONE else View.VISIBLE
            battery.visibility = if (b) View.GONE else View.VISIBLE
            val o = !settings.connectPopup || ConnectPopup.canOverlay(this)
            overlay.visibility = if (o) View.GONE else View.VISIBLE
            val c = !settings.announceCalls || hasCallerPermissions()
            names.visibility = if (c) View.GONE else View.VISIBLE
            box.visibility = if (p && n && c && b && o) View.GONE else View.VISIBLE
        }
        return box
    }
}
