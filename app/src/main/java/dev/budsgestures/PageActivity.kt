package dev.budsgestures

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Feature pages, like the Galaxy Wearable / Galaxy Buds Client menus. */
class PageActivity : Activity() {

    enum class Page { NOISE, EQUALIZER, FIND, TOUCH, GESTURES, ADVANCED, SYSTEM, BATTERY }

    companion object {
        fun open(ctx: Context, page: Page) =
            ctx.startActivity(Intent(ctx, PageActivity::class.java).putExtra("page", page.name))
    }

    private lateinit var ui: Ui
    private lateinit var settings: Settings

    /** Call log gives the ringing number, contacts turns it into a name (both optional). */
    private fun callerPermissionsMissing() = listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS)
        .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    private fun askCallerPermissions() {
        val missing = callerPermissionsMissing()
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 7)
    }
    private val refresh: () -> Unit = { ui.refresh() }

    /** The connection, or null (with a message) if the buds aren't connected. */
    private fun link(): BudsLink? {
        val l = GestureService.instance?.link
        if (l == null || !Buds.connected) { ui.toast("Connect your buds first (Start on the main screen)"); return null }
        return l
    }

    private val connected get() = Buds.connected && GestureService.instance != null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppState.init(this)
        ui = Ui(this)
        settings = Settings(this)
        when (Page.valueOf(intent.getStringExtra("page") ?: Page.NOISE.name)) {
            Page.NOISE -> noise()
            Page.EQUALIZER -> equalizer()
            Page.FIND -> find()
            Page.TOUCH -> touch()
            Page.GESTURES -> gestures()
            Page.ADVANCED -> advanced()
            Page.SYSTEM -> system()
            Page.BATTERY -> battery()
        }
    }

    private val isGesturesPage get() = intent.getStringExtra("page") == Page.GESTURES.name

    override fun onResume() {
        super.onResume(); AppState.addListener(refresh); ui.refresh()
        if (isGesturesPage) { AppState.gesturesPageVisible = true; GestureService.instance?.updateSensor() }
    }
    override fun onPause() {
        AppState.removeListener(refresh)
        if (isGesturesPage) { AppState.gesturesPageVisible = false; GestureService.instance?.updateSensor() }
        super.onPause()
    }

    private fun notConnectedNote(root: LinearLayout) {
        val n = ui.note("Buds not connected – settings can't be changed right now.")
        ui.bind { n.visibility = if (connected) View.GONE else View.VISIBLE }
        root.addView(n)
    }

    // ------------------------------------------------------------------ pages

    private fun noise() {
        val root = ui.screen("Noise control", back = true)
        notConnectedNote(root)
        root.addView(ui.sectionLabel("Noise cancelling"))
        root.addView(ui.card(
            ui.switchRow("Active noise cancelling", "Reduces low-frequency background noise",
                get = { Buds.anc }, enabled = { connected }) { on -> link()?.setAnc(on) },
            ui.switchRow("Relieve pressure with ambient sound",
                "Lets in a little outside sound so your ears feel less blocked",
                get = { Buds.relieveAmbient == true }, enabled = { connected && Buds.relieveAmbient != null }) { on -> link()?.setRelieveAmbient(on) },
        ))
        root.addView(ui.note("Buds Live have no ambient-sound mode; with noise cancelling off you hear your surroundings through the open design."))
    }

    private fun equalizer() {
        val root = ui.screen("Equalizer", back = true)
        notConnectedNote(root)
        root.addView(ui.sectionLabel("Preset"))
        root.addView(ui.card(*ui.choiceRows(BudsProtocol.EQ_PRESETS, get = { Buds.equalizer }) { i -> link()?.setEqualizer(i) }.toTypedArray()))
        root.addView(ui.sectionLabel("Balance"))
        val balance = ui.slider("Left / right balance", "Left", "Right", 32, get = { Buds.stereoBalance ?: 16 }) { v -> link()?.setStereoBalance(v) }
        ui.bind { balance.alpha = if (connected && Buds.stereoBalance != null) 1f else 0.45f }
        root.addView(ui.card(balance))
        root.addView(ui.note("Centre is the default. Needs buds firmware that supports it."))
    }

    private fun find() {
        val root = ui.screen("Find my earbuds", back = true)
        notConnectedNote(root)
        root.addView(ui.note("Plays a loud beeping sound from the earbuds. Take them out of your ears first."))
        root.addView(ui.card(ui.padded(ui.bigButton(
            label = { if (Buds.finding) "Stop sound" else "Play sound" },
            primary = { !Buds.finding },
        ) { val l = link() ?: return@bigButton; if (Buds.finding) l.findStop() else l.findStart() })).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(16)
        })
        root.addView(ui.sectionLabel("Mute one earbud"))
        root.addView(ui.card(
            ui.switchRow("Mute left", "Only the right earbud beeps", get = { Buds.muteL }, enabled = { connected }) { on -> link()?.muteEarbuds(on, Buds.muteR) },
            ui.switchRow("Mute right", "Only the left earbud beeps", get = { Buds.muteR }, enabled = { connected }) { on -> link()?.muteEarbuds(Buds.muteL, on) },
        ))
    }

    private fun touch() {
        val root = ui.screen("Touch controls", back = true)
        root.addView(ui.card(
            ui.switchRow("Lock touch controls", "For wet hands, washing or rain – head gestures keep working",
                get = { AppState.touchLocked == true }, enabled = { connected }) { on -> GestureService.instance?.setTouchpadLock(on) },
        ))

        root.addView(ui.sectionLabel("Touch & hold"))
        val labels = Buds.TOUCH_OPTIONS.values.toList()
        val values = Buds.TOUCH_OPTIONS.keys.toList()
        fun current(left: Boolean): Int {
            val v = if (left) Buds.touchL else Buds.touchR
            return if (v == BudsProtocol.TOUCH_OTHER_L || v == BudsProtocol.TOUCH_OTHER_R) values.indexOf(0) else values.indexOf(v).coerceAtLeast(0)
        }
        fun setSide(left: Boolean, idx: Int) {
            val l = link() ?: return
            var v = values[idx]
            if (v == 0) v = if (left) BudsProtocol.TOUCH_OTHER_L else BudsProtocol.TOUCH_OTHER_R
            val newL = if (left) v else Buds.touchL
            val newR = if (left) Buds.touchR else v
            l.setTouchOptions(newL, newR)
            settings.setTouchPref(AppState.deviceName, newL, newR)   // kept for this pair
            settings.touchToRestore = null
        }
        root.addView(ui.card(
            ui.actionRow("Left earbud", sub = { Buds.touchLabel(Buds.touchL) }) { ui.pick("Left touch & hold", labels, current(true)) { setSide(true, it) } },
            ui.actionRow("Right earbud", sub = { Buds.touchLabel(Buds.touchR) }) { ui.pick("Right touch & hold", labels, current(false)) { setSide(false, it) } },
        ))
        root.addView(ui.card(
            ui.segmented("Volume speed while holding", "With \"Volume\" chosen above: how fast the volume changes while you hold a bud",
                listOf("Slow", "Normal", "Fast", "Very fast"), get = { settings.holdVolumeSpeed }) { settings.holdVolumeSpeed = it },
        ))
        root.addView(ui.note("For volume, choose \"Volume\": the buds keep changing it for as long as you hold " +
            "(left down, right up), also in calls. \"Other\" lets this app decide what a hold does (below) – the buds " +
            "only send one signal per hold then, so it's better for lock, assistant or declining WhatsApp calls."))

        root.addView(ui.sectionLabel("YouTube Shorts & Instagram Reels"))
        root.addView(ui.card(
            ui.actionRow("Tap to pause Shorts & Reels", sub = {
                if (ScreenTapService.instance != null) "On – a tap on either bud pauses and plays"
                else "Off – tap here, then turn on \"Buds Gestures – tap for Shorts & Reels\""
            }) { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
        ))
        root.addView(ui.note("Shorts and Reels ignore the buds' play/pause, so the app taps the middle of the screen for you – " +
            "only in YouTube and Instagram, only with the screen on. It uses Accessibility, which only tells it which app is open."))

        root.addView(ui.sectionLabel("This app's hold actions (\"Other\")"))
        val actions = HoldAction.entries
        root.addView(ui.card(
            ui.actionRow("Left hold", sub = { settings.leftHold.label }) {
                ui.pick("Left hold", actions.map { it.label }, actions.indexOf(settings.leftHold)) { settings.leftHold = actions[it] }
            },
            ui.actionRow("Right hold", sub = { settings.rightHold.label }) {
                ui.pick("Right hold", actions.map { it.label }, actions.indexOf(settings.rightHold)) { settings.rightHold = actions[it] }
            },
            ui.switchRow("Hold to decline calls", "Decline a ringing phone or WhatsApp call", get = { settings.holdDeclines }) { settings.holdDeclines = it },
        ))
        root.addView(ui.note("\"Open assistant\" needs \"Display over other apps\" (the connect pop-up permission). " +
            "Don't hold both earbuds at once: holding both for about 3 s is Samsung's built-in gesture for pairing mode."))

        root.addView(ui.sectionLabel("Calls"))
        root.addView(ui.card(
            ui.switchRow("Double tap ends calls", "Double tap either bud to decline a ringing call or hang up, phone or WhatsApp",
                get = { settings.doubleTapEnds }) { settings.doubleTapEnds = it },
            ui.switchRow("Touch & hold ends calls", "During any call (phone or WhatsApp) touch & hold switches to ending the call, " +
                "then goes back to your setting (e.g. Volume) afterwards", get = { settings.holdEndsCalls }) { settings.holdEndsCalls = it },
        ))
    }

    private fun gestures() {
        val root = ui.screen("Head gestures", back = true)
        root.addView(ui.card(
            ui.switchRow("Test mode", "Beep and log what a gesture would do – nothing is answered, paused or locked", get = { settings.testMode }) { settings.testMode = it },
        ))
        root.addView(ui.sectionLabel("Sensitivity"))
        root.addView(ui.card(
            ui.segmented("Nod", "How small a nod still counts – less sensitive means fewer accidental nods",
                Settings.LEVEL_NAMES, get = { settings.nodLevel }) {
                settings.nodLevel = it; GestureService.instance?.applySettings()
                ui.toast("Nod: ${Settings.LEVEL_NAMES[it]} – needs %.2f".format(Settings.NOD_LEVELS[it]))
            },
            ui.segmented("Shake", "How small a shake still counts – less sensitive means fewer accidental pauses",
                Settings.LEVEL_NAMES, get = { settings.shakeLevel }) {
                settings.shakeLevel = it; GestureService.instance?.applySettings()
                ui.toast("Shake: ${Settings.LEVEL_NAMES[it]} – needs %.2f".format(Settings.SHAKE_LEVELS[it]))
            },
        ))
        root.addView(ui.note("Walking about or moving a lot? Choose Less or Least. The log's \"needs\" numbers show the current setting."))
        root.addView(ui.sectionLabel("Fit"))
        root.addView(ui.card(
            ui.actionRow("Calibrate head gestures", sub = {
                val name = AppState.deviceName
                when {
                    name.isNotEmpty() && settings.headAxes(name) != null -> "Calibrated for $name"
                    GestureService.instance?.gestureAxesDontFit == true -> "Recommended – these buds sit differently from the built-in settings"
                    else -> "Not calibrated – takes 20 s: turn, nod, tilt"
                }
            }) { startActivity(Intent(this, CalibrateActivity::class.java)) },
            ui.actionRow("Reset calibration", staticSub = "Go back to the built-in settings for these buds") {
                val name = AppState.deviceName
                if (settings.headAxes(name) == null) { ui.toast("These buds aren't calibrated"); return@actionRow }
                ui.confirm("Reset calibration?",
                    "Head gestures for ${name.ifEmpty { "these buds" }} will go back to the built-in settings. " +
                        "You can calibrate again any time.", "Reset") {
                    settings.setHeadAxes(name, null); GestureService.instance?.applySettings()
                    AppState.log("Head calibration reset for $name")
                    ui.toast("Calibration reset")
                }
            },
        ))
        root.addView(ui.card(
            ui.actionRow("Record head movement (60 s)", sub = {
                if (GestureService.instance?.isRecording == true) "Recording…" else "For fixing missed gestures – saved to Downloads, send it to the developer"
            }) {
                val svc = GestureService.instance
                if (svc == null || !AppState.connection.startsWith("Connected")) { ui.toast("Connect your buds first"); return@actionRow }
                svc.startMotionRecording()
                ui.toast("Starts in 5 s – put your phone away and walk, nodding and shaking now and then")
            },
        ))
        root.addView(ui.sectionLabel("Gestures"))
        root.addView(ui.card(
            ui.switchRow("Head gestures", "Master switch – also in Quick settings on the home screen", get = { settings.gesturesOn }) {
                settings.gesturesOn = it
                GestureService.instance?.updateSensor()   // off = the buds' sensor stops too (battery)
            },
            ui.switchRow("Ringing call", "Nod once to answer · shake once to decline", get = { settings.callGestures }) { settings.callGestures = it },
            ui.switchRow("Look up for Gemini", "Look up and hold for a second to talk to Gemini. Keeps head tracking on whenever you wear the buds, so it uses more battery.",
                get = { settings.lookUpAssistant }) {
                settings.lookUpAssistant = it
                GestureService.instance?.updateSensor()
                if (it && !android.provider.Settings.canDrawOverlays(this))
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
            },
            ui.switchRow("Tell me when gestures stop", "Says \"Head gestures paused\" in your buds if they stop working, and when they're back",
                get = { settings.speakStatus }) { settings.speakStatus = it },
            ui.switchRow("Say who's calling", "Announces the caller in your buds – phone and WhatsApp calls",
                get = { settings.announceCalls }) { settings.announceCalls = it; if (it) askCallerPermissions() },
            ui.actionRow("Names for phone calls", sub = {
                if (callerPermissionsMissing().isEmpty()) "On – saved contacts are said by name"
                else "Tap to allow call log and contacts – otherwise phone calls are just \"Incoming call\""
            }) { askCallerPermissions() },
            ui.switchRow("Hang up", "Tilt your head left and hold – a beep every second – then the call ends. Straighten up to cancel.",
                get = { settings.tiltHangUp }) { settings.tiltHangUp = it },
            ui.segmented("Hold the tilt for", null, listOf("1 s", "2 s", "3 s", "4 s", "5 s"),
                get = { settings.hangUpSeconds - 1 }) { settings.hangUpSeconds = it + 1; GestureService.instance?.applySettings() },
            ui.segmented("Countdown beep", "Very loud also turns the call volume up for each beep, so the other person is briefly louder too",
                listOf("Normal", "Loud", "Very loud"),
                get = { settings.countdownLoudness }) { settings.countdownLoudness = it },
            ui.switchRow("Music", "Nod to play · shake to pause", get = { settings.mediaGestures }) { settings.mediaGestures = it },
            ui.segmented("For music, nod or shake", null, listOf("Once", "Twice"),
                get = { if (settings.singleMusic) 0 else 1 }) { settings.singleMusic = it == 0 },
        ))
        root.addView(ui.sectionLabel("Practice"))
        root.addView(ui.card(
            ui.actionRow("Practice call", staticSub = "Your phone rings – nod to answer, shake to decline, then tilt left & hold to hang up") {
                PracticeCallActivity.start(this, inCall = false)
            },
            ui.actionRow("Practise hanging up", staticSub = "Starts already in a call – tilt left & hold") {
                PracticeCallActivity.start(this, inCall = true)
            },
        ))
        root.addView(ui.note("Pretend calls only – nothing real is answered or hung up."))

        root.addView(ui.sectionLabel("Live"))
        val live = ui.text("", 13f, Ui.C.SUB).apply { typeface = Typeface.MONOSPACE }
        ui.bind {
            val wear = listOf(Buds.placementL, Buds.placementR).joinToString(" / ") { it.label }
            val axes = (GestureService.instance?.gestureAxesSource ?: "–") +
                if (GestureService.instance?.sensorDrifting == true) "\nSensor  DRIFTING – put the buds in the case for 10 s" else ""
            live.text = "Head tracking  %.1f/s\nWearing  %s\nAxes  $axes\nNod   %+.2f\nTurn  %+.2f\nTilt  %+.2f  (left +)".format(
                AppState.samplesPerSec, wear, AppState.nodDev, AppState.shakeDev, AppState.tiltDev)
        }
        root.addView(ui.card(ui.padded(live)))
    }

    private fun advanced() {
        val root = ui.screen("Advanced", back = true)
        notConnectedNote(root)
        root.addView(ui.card(
            ui.switchRow("Seamless earbud connection", "Lets the buds switch between your Samsung devices on the same account",
                get = { Buds.seamless }, enabled = { connected }) { on -> link()?.setSeamless(on) },
            ui.switchRow("Call path control", "Controls whether calls are routed to the earbuds automatically",
                get = { Buds.callPathControl == true }, enabled = { connected && Buds.callPathControl != null }) { on -> link()?.setCallPathControl(on) },
        ))
        root.addView(ui.sectionLabel("Wear detection"))
        root.addView(ui.card(
            ui.switchRow("Pause when you take them out", "When both buds are out of your ears, music and videos pause",
                get = { settings.pauseOnRemove }) { settings.pauseOnRemove = it },
            ui.switchRow("Resume when you put them back", "Carries on with what was paused, as soon as one bud is back in",
                get = { settings.resumeOnWear }) { settings.resumeOnWear = it },
        ))
        root.addView(ui.note("Uses the buds' in-ear sensors and needs notification access. Nothing happens during calls."))

        root.addView(ui.sectionLabel("App"))
        root.addView(ui.card(
            ui.switchRow("Connect automatically", "Start when your Galaxy Buds connect over Bluetooth",
                get = { settings.autoConnect }) { settings.autoConnect = it },
            ui.switchRow("Stay ready", "Keep waiting in the background after the buds disconnect, so gestures are back as soon as they reconnect " +
                "(recommended – otherwise the phone may not wake the app)", get = { settings.stayReady }) { settings.stayReady = it },
            ui.switchRow("Start after reboot", "Also start when the phone starts, even before the buds connect", get = { settings.startOnBoot }) { settings.startOnBoot = it },
            ui.switchRow("Pop-up when buds connect", "A card with both earbuds and the case shows for a few seconds",
                get = { settings.connectPopup }) { settings.connectPopup = it },
            ui.segmented("Pop-up position", null, listOf("Top", "Bottom"),
                get = { if (settings.popupTop) 0 else 1 }) { settings.popupTop = it == 0 },
            ui.actionRow("Allow pop-up over other apps", sub = {
                if (ConnectPopup.canOverlay(this)) "Allowed – the full pop-up card is used"
                else "Not allowed – a small notification is shown instead. Tap to allow."
            }) {
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:$packageName")))
            },
            ui.actionRow("Show the pop-up now", staticSub = "Preview it without reconnecting your buds") {
                if (!Buds.connected) ui.toast("Connect your buds first") else ConnectPopup.show(this)
            },
        ))
    }

    private fun battery() {
        val root = ui.screen("Battery history", back = true)
        var rangeDays = 1
        root.addView(ui.card(ui.segmented("Show", null, listOf("24 hours", "7 days", "30 days"),
            get = { when (rangeDays) { 1 -> 0; 7 -> 1; else -> 2 } }) { rangeDays = listOf(1, 7, 30)[it] }))

        val chart = BatteryChartView(this)
        val legend = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(10), 0, 0)
            addView(ui.text("●  Left", 13f, BatteryChartView.LEFT, bold = true))
            addView(ui.text("●  Right", 13f, BatteryChartView.RIGHT, bold = true).apply { setPadding(ui.dp(20), 0, 0, 0) })
        }
        root.addView(ui.card(
            ui.segmented("Say when a bud is low", "Spoken in your buds once per bud – some buds switch off with 20–30 % still showing",
                listOf("Off", "20 %", "25 %", "30 %", "35 %"),
                get = { listOf(0, 20, 25, 30, 35).indexOf(settings.lowBatteryWarn).coerceAtLeast(0) }) {
                settings.lowBatteryWarn = listOf(0, 20, 25, 30, 35)[it]
            },
        ))
        root.addView(ui.sectionLabel("Levels"))
        root.addView(ui.card(ui.padded(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; addView(chart); addView(legend)
        })))

        root.addView(ui.sectionLabel("While in your ears"))
        val stats = ui.text("", 15f, Ui.C.TEXT)
        val advice = ui.text("", 13f, Ui.C.SUB).apply { setPadding(0, ui.dp(10), 0, 0) }
        root.addView(ui.card(ui.padded(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; addView(stats); addView(advice)
        })))

        root.addView(ui.sectionLabel("Changes"))
        val list = ui.text("", 12f, Ui.C.SUB).apply { typeface = Typeface.MONOSPACE }
        root.addView(ui.card(ui.padded(list)))

        var shown: List<BatteryHistory.Entry> = emptyList()
        root.addView(ui.card(
            ui.actionRow("Copy as CSV", staticSub = "Paste into a spreadsheet") {
                LogActivity.copyToClipboard(this, BatteryHistory.csv(shown))
            },
            ui.actionRow("Share", staticSub = null) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(Intent.EXTRA_TEXT, BatteryHistory.csv(shown))
                }, "Share battery history"))
            },
            ui.actionRow("Clear history", staticSub = null) {
                ui.confirm("Clear battery history?", "All saved battery levels will be deleted.", "Clear") { BatteryHistory.clear() }
            },
        ).apply { (layoutParams as? LinearLayout.LayoutParams)?.topMargin = ui.dp(16) })
        root.addView(ui.note("Battery is recorded while this app is connected to your buds. " +
            "A bud usually drains faster when it's worn alone, or when it's the one handling calls and the microphone."))

        val placeName = BudsProtocol.Placement.entries
        val fmt = java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault())
        ui.bind {
            val now = System.currentTimeMillis()
            val from = now - rangeDays * 86_400_000L
            shown = BatteryHistory.since(from)
            chart.fromMs = from; chart.toMs = now; chart.entries = shown
            val s = BatteryHistory.stats(shown)
            fun rate(v: Double?) = v?.let { "%.0f%% per hour".format(it) } ?: "not enough data yet"
            // (formatted in parts: a rate like "12% per hour" inside a format string crashed the page)
            fun hours(h: Double) = "%.1f h in ear".format(h)
            stats.text = "Left:  ${rate(s.perHourL)}  ·  ${hours(s.wornHoursL)}\nRight: ${rate(s.perHourR)}  ·  ${hours(s.wornHoursR)}"
            val l = s.perHourL; val r = s.perHourR
            advice.text = when {
                l != null && r != null && maxOf(l, r) > 1.4 * minOf(l, r) && maxOf(l, r) - minOf(l, r) >= 3 -> {
                    val faster = if (l > r) "left" else "right"
                    "The $faster bud drains noticeably faster. If you often use it alone or for calls, that's normal; " +
                        "if not, its battery may be wearing out – try a self test in About & system."
                }
                kotlin.math.abs(s.wornHoursL - s.wornHoursR) > 0.5 ->
                    "One bud has been in your ear longer than the other, which explains uneven levels."
                else -> "Both buds drain about the same."
            }
            list.text = shown.takeLast(20).reversed().joinToString("\n") { e ->
                "%s  L %3d%%  R %3d%%%s  %s/%s".format(fmt.format(java.util.Date(e.t)), e.left, e.right,
                    e.case?.let { "  case %3d%%".format(it) } ?: "",
                    placeName.getOrNull(e.placeL)?.label ?: "?", placeName.getOrNull(e.placeR)?.label ?: "?")
            }.ifEmpty { "Nothing recorded yet – connect your buds." }
        }
    }

    private fun system() {
        val root = ui.screen("About & system", back = true)
        notConnectedNote(root)
        if (connected) GestureService.instance?.link?.requestVersions()

        root.addView(ui.sectionLabel("Earbuds"))
        fun info(title: String, value: () -> String) = ui.actionRow(title, sub = value) {}
        root.addView(ui.card(
            info("Model") { "Galaxy Buds Live (SM-R180) · ${AppState.deviceName}" },
            info("Firmware") { Buds.versions?.let { "Left ${it.firmwareL} · Right ${it.firmwareR}" } ?: "–" },
            info("Hardware") { Buds.versions?.let { "Left ${it.hardwareL} · Right ${it.hardwareR}" } ?: "–" },
            info("Touch firmware") { Buds.versions?.let { "Left ${it.touchL} · Right ${it.touchR}" } ?: "–" },
            info("Status revision") { if (Buds.revision > 0) Buds.revision.toString() else "–" },
        ))

        root.addView(ui.sectionLabel("Self test"))
        val results = ui.text("", 14f, Ui.C.SUB)
        val fmt = SimpleDateFormat("HH:mm", Locale.US)
        ui.bind {
            val r = Buds.selfTest
            results.text = if (r == null) "Checks the earbuds' sensors, battery and firmware."
            else "Last run ${fmt.format(Date(Buds.selfTestAt))}\n\n" + r.joinToString("\n") { (name, ok) -> (if (ok) "✓  " else "✗  ") + name }
        }
        root.addView(ui.card(ui.padded(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(results)
            addView(ui.bigButton({ "Run self test" }) { link()?.selfTest() }.apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(16)
            })
        })))
        root.addView(ui.note("A proximity-sensor \"✗\" is common when the buds aren't in your ears during the test."))

        root.addView(ui.sectionLabel("Reset"))
        root.addView(ui.card(
            ui.actionRow("Pairing mode", staticSub = "Disconnect and make the buds visible to pair a new device") {
                ui.confirm("Enter pairing mode?", "The buds disconnect from this phone and become visible for pairing.", "Pairing mode") { link()?.pairingMode() }
            },
            ui.actionRow("Factory reset", staticSub = "Restore the buds to factory settings") {
                ui.confirm("Factory reset the buds?",
                    "All buds settings are reset and they disconnect. You'll need to pair them again with every device (phone, laptop).",
                    "Reset") { link()?.factoryReset() }
            },
        ))
        root.addView(ui.note("Based on the open-source Galaxy Buds Client by Tim Schneeberger (GPL-3.0)."))
    }
}
