package com.honk.color

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.honk.color.service.HonkServiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Quick Settings tile: one tap toggles the Honk Core process. */
class HonkTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val status = StatusParser.parse(HonkServiceController.status().output)
            if (status.isRunning) {
                HonkServiceController.stop()
            } else {
                HonkServiceController.start()
            }
            refresh()
        }
    }

    private fun refresh() {
        scope.launch {
            val status = StatusParser.parse(HonkServiceController.status().output)
            val running = status.isRunning
            val tile = qsTile ?: return@launch
            tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.label = if (running) "Honk 运行中" else "Honk 已停止"
            tile.updateTile()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
