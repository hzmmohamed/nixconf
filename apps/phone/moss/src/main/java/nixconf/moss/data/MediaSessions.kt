package nixconf.moss.data

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nixconf.moss.model.MediaAction
import nixconf.moss.model.Playback
import nixconf.moss.model.Track
import nixconf.moss.model.hideAt
import nixconf.moss.model.pickTrack

/**
 * The players' MediaSessions, read through [MossListener]'s access. Watched only while home is
 * resumed ([resume]/[pause]): no listener or callback is registered otherwise.
 */
class MediaSessions(private val context: Context, private val scope: CoroutineScope, private val onError: (String) -> Unit) {
    /** What the strip shows (17A), null for nothing. */
    var track by mutableStateOf<Track?>(null)
        private set

    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var controllers: List<MediaController> = emptyList()
    private val callbacks = mutableMapOf<MediaController, MediaController.Callback>()
    private var current: MediaController? = null
    private var watching = false
    private var hideJob: Job? = null
    private val labels = mutableMapOf<String, String>()
    /** First time a paused session was seen, for players that leave lastPositionUpdateTime unset. */
    private val pausedSeen = mutableMapOf<String, Long>()

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list -> watch(list.orEmpty()) }

    /** Home resumed: start watching, if notification access is granted. */
    fun resume() {
        if (watching) return
        if (manager == null || !MossListener.granted(context)) {
            track = null
            return
        }
        try {
            val component = MossListener.component(context)
            manager.addOnActiveSessionsChangedListener(sessionsChanged, component, handler)
            watching = true
            watch(manager.getActiveSessions(component))
        } catch (e: SecurityException) {
            // Access withdrawn between the check and the call.
            watching = false
            track = null
        }
    }

    /** Home paused: drop every listener and callback. The last track stays drawn until resume. */
    fun pause() {
        if (!watching) return
        watching = false
        runCatching { manager?.removeOnActiveSessionsChangedListener(sessionsChanged) }
        unwatchAll()
        hideJob?.cancel()
    }

    fun act(action: MediaAction) {
        val c = current ?: return
        val t = track ?: return
        when (action) {
            MediaAction.PLAY_PAUSE -> if (t.playback == Playback.PLAYING) c.transportControls.pause() else c.transportControls.play()
            MediaAction.NEXT -> c.transportControls.skipToNext()
            MediaAction.OPEN -> open(c, t)
        }
    }

    private fun open(c: MediaController, t: Track) {
        val sent = c.sessionActivity?.let { pi ->
            runCatching {
                if (Build.VERSION.SDK_INT >= 34) {
                    // Moss is in front: lend it to the player's PendingIntent (Android 14's rule).
                    @Suppress("DEPRECATION")
                    val opts = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    pi.send(context, 0, null, null, null, null, opts.toBundle())
                } else {
                    pi.send()
                }
            }.isSuccess
        } ?: false
        if (sent) return
        // No session activity (or it was cancelled): the player's launcher activity.
        val launched = context.packageManager.getLaunchIntentForPackage(t.pkg)?.let { intent ->
            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        } ?: false
        if (!launched) onError("Can't open ${t.app}")
    }

    private fun watch(list: List<MediaController>) {
        unwatchAll()
        controllers = list
        list.forEach { c ->
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = recompute()
                override fun onMetadataChanged(metadata: MediaMetadata?) = recompute()
                override fun onSessionDestroyed() = recompute()
            }
            c.registerCallback(cb, handler)
            callbacks[c] = cb
        }
        recompute()
    }

    private fun unwatchAll() {
        callbacks.forEach { (c, cb) -> runCatching { c.unregisterCallback(cb) } }
        callbacks.clear()
        controllers = emptyList()
        current = null
    }

    private fun recompute() {
        val now = SystemClock.elapsedRealtime()
        val pairs = controllers.mapNotNull { c -> toTrack(c, now)?.let { it to c } }
        pausedSeen.keys.retainAll(pairs.filter { it.first.playback == Playback.PAUSED }.map { it.first.id }.toSet())
        val picked = pickTrack(pairs.map { it.first }, now)
        track = picked
        current = pairs.firstOrNull { it.first == picked }?.second
        // A paused track hides 15 min after its pause, even while home stays open.
        hideJob?.cancel()
        hideAt(picked)?.let { at ->
            hideJob = scope.launch {
                delay((at - now).coerceAtLeast(0) + 1_000)
                if (watching) recompute()
            }
        }
    }

    private fun toTrack(c: MediaController, now: Long): Track? {
        val state = c.playbackState ?: return null
        val meta = c.metadata ?: return null
        val playback = when (state.state) {
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
            -> Playback.PLAYING
            PlaybackState.STATE_PAUSED -> Playback.PAUSED
            else -> Playback.STOPPED
        }
        val id = c.sessionToken.toString()
        val stamped = state.lastPositionUpdateTime.takeIf { it > 0 }
        val updatedAt = when {
            stamped != null -> stamped
            playback == Playback.PAUSED -> pausedSeen.getOrPut(id) { now }
            else -> now
        }
        val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE) ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
        val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        return Track(
            id = id,
            pkg = c.packageName,
            app = label(c.packageName),
            title = title,
            artist = artist,
            playback = playback,
            updatedAt = updatedAt,
            position = state.position.coerceAtLeast(0),
            speed = state.playbackSpeed.takeIf { it > 0f } ?: 1f,
            duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 },
        )
    }

    private fun label(pkg: String): String = labels.getOrPut(pkg) {
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }
}
