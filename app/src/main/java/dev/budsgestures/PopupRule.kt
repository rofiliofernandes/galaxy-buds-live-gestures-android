package dev.budsgestures

import dev.budsgestures.BudsProtocol.Placement

/**
 * When the battery card shows: once each time the buds come back from the case, and never just
 * because the settings channel dropped for a moment. Pure Kotlin, tested on the JVM.
 *
 * Closing the case usually cuts Bluetooth, and then the next connection shows it. With the lid left
 * open the buds can stay connected all along, so going into the case and out again counts as well.
 */
class PopupRule {
    private var reconnecting = false    // Bluetooth was gone: show as soon as they're back
    private var inCase = false          // both went into the case while connected: show when one comes out
    private var wereOut = false

    fun bluetoothGone() { reconnecting = true }

    /** Call on every status; true = show the card now. */
    fun update(ready: Boolean, left: Placement, right: Placement): Boolean {
        if (!ready) return false
        fun cased(p: Placement) = p == Placement.IN_CASE || p == Placement.CLOSED_CASE
        fun out(p: Placement) = p == Placement.WEARING || p == Placement.IDLE
        val anyOut = out(left) || out(right)
        if (cased(left) && cased(right) && wereOut) { inCase = true; wereOut = false }
        val show = reconnecting || (inCase && anyOut)
        if (show) { reconnecting = false; inCase = false }
        if (anyOut) wereOut = true
        return show
    }
}

private val MAC = Regex("(?i)\\b(?:[0-9a-f]{2}:){5}[0-9a-f]{2}\\b")
private val CALLER = Regex("Call from .*?(, on [^,\"]*)?\"")

/** Logs get shared to report problems: leave out who called and the buds' Bluetooth address. */
fun hidePrivate(s: String): String =
    s.replace(MAC, "(address hidden)").replace(CALLER) { "Call from (name hidden)${it.groupValues[1]}\"" }
