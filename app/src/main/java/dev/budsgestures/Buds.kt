package dev.budsgestures

/** Latest known state of the connected buds (updated from their status messages). */
object Buds {
    @Volatile var connected = false
    @Volatile var revision = 0
    @Volatile var batteryL = -1
    @Volatile var batteryR = -1
    @Volatile var placementL = BudsProtocol.Placement.DISCONNECTED
    @Volatile var placementR = BudsProtocol.Placement.DISCONNECTED

    /** Last valid case level and when it was reported (the buds send "unavailable" when the lid is closed). */
    @Volatile var caseBattery: Int? = null
    @Volatile var caseUpdatedAt = 0L
    @Volatile var caseAvailableNow = false

    @Volatile var anc = false
    @Volatile var equalizer = 0
    @Volatile var stereoBalance: Int? = null
    @Volatile var relieveAmbient: Boolean? = null
    @Volatile var seamless = true
    @Volatile var callPathControl: Boolean? = null
    @Volatile var touchL = 0
    @Volatile var colorL = 0
    @Volatile var colorR = 0
    @Volatile var touchR = 0

    @Volatile var finding = false
    @Volatile var muteL = false
    @Volatile var muteR = false

    @Volatile var details: BudsProtocol.BatteryDetails? = null
    @Volatile var versions: BudsProtocol.Versions? = null
    @Volatile var selfTest: List<Pair<String, Boolean>>? = null
    @Volatile var selfTestAt = 0L

    fun applyStatus(s: BudsProtocol.Status) {
        revision = s.revision
        batteryL = s.batteryL; batteryR = s.batteryR
        placementL = s.placementL; placementR = s.placementR
        caseAvailableNow = s.batteryCase != null
        if (s.batteryCase != null) { caseBattery = s.batteryCase; caseUpdatedAt = System.currentTimeMillis() }
        BatteryHistory.record(s.batteryL, s.batteryR, s.batteryCase, s.placementL.ordinal, s.placementR.ordinal, AppState.deviceName)
    }

    fun applyExtended(e: BudsProtocol.ExtendedStatus) {
        applyStatus(e.status)
        equalizer = e.equalizer
        anc = e.anc
        seamless = e.seamless
        relieveAmbient = e.relieveAmbient
        stereoBalance = e.stereoBalance
        callPathControl = e.callPathControl
        touchL = e.touchL; touchR = e.touchR
        colorL = e.colorL; colorR = e.colorR
    }

    fun reset() {
        connected = false
        placementL = BudsProtocol.Placement.DISCONNECTED; placementR = BudsProtocol.Placement.DISCONNECTED
        caseAvailableNow = false
        finding = false
        details = null
    }

    /** Touch & hold options on Buds Live (byte values from Galaxy Buds Client's touch map). */
    val TOUCH_OPTIONS = linkedMapOf(
        1 to "Voice assistant",
        2 to "Noise cancelling",
        3 to "Volume",
        4 to "Spotify",
        0 to "Other – this app's action",   // 5 (left) / 6 (right) on the buds
    )

    fun touchLabel(v: Int) = when (v) {
        BudsProtocol.TOUCH_OTHER_L, BudsProtocol.TOUCH_OTHER_R -> "Other – this app's action"
        else -> TOUCH_OPTIONS[v] ?: "Unknown"
    }
}
