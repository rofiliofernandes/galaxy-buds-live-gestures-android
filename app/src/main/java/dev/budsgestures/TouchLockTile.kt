package dev.budsgestures

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick-settings tile ("swipe down → tap") to lock/unlock the buds' touch controls. */
class TouchLockTile : TileService() {

    companion object {
        fun refresh(ctx: Context) {
            try { TileService.requestListeningState(ctx, ComponentName(ctx, TouchLockTile::class.java)) } catch (_: Exception) {}
        }
    }

    override fun onStartListening() = update()

    override fun onClick() {
        val svc = GestureService.instance
        if (svc == null) {
            qsTile?.let { it.subtitleOrLabel("App not running"); it.updateTile() }
            return
        }
        svc.toggleTouchpadLock()
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        val locked = AppState.touchLocked
        tile.label = "Buds touch"
        tile.icon = Icon.createWithResource(this, android.R.drawable.ic_lock_lock)
        tile.state = when {
            GestureService.instance == null || locked == null -> Tile.STATE_UNAVAILABLE
            locked -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.subtitleOrLabel(when (locked) { true -> "Locked"; false -> "Unlocked"; null -> "Not connected" })
        tile.updateTile()
    }

    private fun Tile.subtitleOrLabel(text: String) {
        if (android.os.Build.VERSION.SDK_INT >= 29) subtitle = text else label = "Buds touch: $text"
    }
}
