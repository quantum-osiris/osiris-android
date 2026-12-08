package org.osiris.android.app.surfaces

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.osiris.android.app.broker.OsirisBrokerRuntime

/**
 * Wave 2 Quick Settings Tile (`TileService`):
 * Displays live Edge Bridge (`:8080`) model state (`gemma3:1b` / `"no model"` / `offline`)
 * and verified Node Beta (`:8790`) status, probing `OsirisBrokerRuntime` on tap.
 */
class OsirisNodeQuickTileService : TileService() {

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartListening() {
        super.onStartListening()
        refreshTileAsync(forceBetaChallenge = false)
    }

    override fun onClick() {
        super.onClick()
        refreshTileAsync(forceBetaChallenge = true)
    }

    private fun refreshTileAsync(forceBetaChallenge: Boolean) {
        val broker = OsirisBrokerRuntime.getOrCreate(applicationContext)
        tileScope.launch {
            val health = runCatching { broker.probeRouteHealth(forceBetaChallenge) }.getOrNull()
            val tile = qsTile ?: return@launch
            tile.label = "OSIRIS Nodes"
            if (health == null) {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "unprobed"
            } else {
                val alphaShort = if (health.edgeBridgeOnline) health.edgeBridgeModel else "offline"
                val betaShort = if (health.betaVerifiedOnline) "β:OK" else "β:off"
                tile.state = if (health.edgeBridgeModelLoaded || health.betaVerifiedOnline) {
                    Tile.STATE_ACTIVE
                } else {
                    Tile.STATE_INACTIVE
                }
                tile.subtitle = "α:$alphaShort · $betaShort"
            }
            tile.updateTile()
        }
    }

    override fun onDestroy() {
        tileScope.cancel()
        super.onDestroy()
    }
}
