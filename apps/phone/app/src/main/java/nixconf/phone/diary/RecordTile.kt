package nixconf.phone.diary

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import nixconf.phone.AppServices
import nixconf.phone.R

/**
 * Quick Settings tile: tap opens [RecordActivity] (source "tile"), collapsing the panel first -
 * [startActivityAndCollapse] needs a [PendingIntent] on API 34+; the plain-[Intent] overload it
 * replaced still works below that, just deprecated.
 */
class RecordTile : TileService() {
    private var job: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        val app = AppServices.of(this)
        job = app.scope.launch {
            app.diaryRecording.state.collect { recState ->
                qsTile?.apply {
                    icon = Icon.createWithResource(this@RecordTile, R.drawable.ic_stat_mic)
                    label = getString(R.string.diary_tile_label)
                    state = if (recState is RecState.Recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    updateTile()
                }
            }
        }
    }

    override fun onStopListening() {
        job?.cancel()
        job = null
        super.onStopListening()
    }

    @Suppress("DEPRECATION")
    override fun onClick() {
        super.onClick()
        val intent = RecordActivity.intentFor(this, RecordActivity.SOURCE_TILE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            startActivityAndCollapse(pending)
        } else {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivityAndCollapse(intent)
        }
    }
}
