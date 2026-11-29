package nixconf.grove

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Quick Settings tile "Grove": the subtitle says what a tap does - "Tap to record" opens
 * [RecordActivity] (source "tile"), collapsing the panel first; "Recording · tap to stop"
 * stops the recording in progress right there, without opening anything.
 * [startActivityAndCollapse] needs a [android.app.PendingIntent] on API 34+; the plain-[Intent]
 * overload it replaced still works below that, just deprecated.
 */
class RecordTile : TileService() {
    private var job: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        val app = GroveServices.of(this)
        job = app.scope.launch {
            app.recording.state.collect { recState ->
                qsTile?.apply {
                    val live = recState.isLive()
                    icon = Icon.createWithResource(this@RecordTile, nixconf.core.R.drawable.ic_mic)
                    label = getString(R.string.diary_tile_label)
                    subtitle = getString(if (live) R.string.diary_tile_recording else R.string.diary_tile_idle)
                    state = if (live) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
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

    // The Intent overload runs only below API 34 (the version check below), where it is the
    // only one there is; lint doesn't see the check.
    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val app = GroveServices.of(this)
        if (app.recording.state.value.isLive()) {
            // The same stop the notification's Stop does; DiaryService sees the state change
            // and ends itself. Off the main thread: stopping drains, fsyncs and reseals meta.
            app.scope.launch(Dispatchers.IO) { app.recording.stop() }
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(RecordActivity.recordIntent(this, RecordActivity.SOURCE_TILE))
        } else {
            val intent = RecordActivity.intentFor(this, RecordActivity.SOURCE_TILE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivityAndCollapse(intent)
        }
    }
}

/** Starting or recording: what the tile and widget show as "tap to stop". */
fun RecState.isLive(): Boolean = this is RecState.Starting || this is RecState.Recording
