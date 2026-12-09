package com.heart.papershade

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class FilterTileService : TileService() {

    override fun onStartListening() = refresh()

    override fun onClick() {
        if (!Access.serviceEnabled(this)) {
            openApp()
            return
        }
        val p = prefs()
        p.edit().putBoolean(Keys.ENABLED, !p.getBoolean(Keys.ENABLED, false)).apply()
        refresh()
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val ready = Access.serviceEnabled(this)
        val on = ready && prefs().getBoolean(Keys.ENABLED, false)
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (ready) null else getString(R.string.tile_needs_setup)
        tile.updateTile()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            )
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }
}
