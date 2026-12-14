package com.assistivechess.app

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile ("★ Best move") in the pull-down shade. Works without
 * the floating card. Add it once: pull down the shade, tap the pencil/edit
 * button, and drag "Best move" into your tiles.
 */
class BestMoveTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let {
            it.state = if (CoachSession.capturing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            it.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        CoachSession.bestMove()
    }
}
