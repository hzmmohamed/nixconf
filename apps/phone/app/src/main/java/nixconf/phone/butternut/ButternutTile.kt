package nixconf.phone.butternut

import nixconf.core.fleet.RouteClient
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import nixconf.phone.AppServices
import nixconf.phone.R

/**
 * Quick Settings tile "Butternut" (decision 8B): the subtitle is how butternut
 * reaches this phone, lit while that route spends data. Fetched when the
 * shade shows the tile; nothing runs in the background for it. A tap
 * refreshes. The fetch also updates the notice (8C).
 */
class ButternutTile : TileService() {
    private var job: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        refresh()
    }

    override fun onStopListening() {
        job?.cancel()
        super.onStopListening()
    }

    private fun refresh() {
        val app = AppServices.of(this)
        show("Checking…", false)
        job?.cancel()
        job = app.scope.launch {
            val route = RouteClient(app.http, ROUTES_URL).fetch()
            val (subtitle, lit) = tileLabel(route)
            show(subtitle, lit)
            RouteNotice.update(this@ButternutTile, route)
        }
    }

    private fun show(subtitle: String, lit: Boolean) {
        qsTile?.apply {
            icon = Icon.createWithResource(this@ButternutTile, nixconf.core.R.drawable.ic_wifi)
            label = getString(R.string.butternut_tile_label)
            this.subtitle = subtitle
            state = if (lit) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
}
