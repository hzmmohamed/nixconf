package nixconf.moss.model

/**
 * Now playing (design/moss-media/decision.md, 15C 16A 17A): what a player's MediaSession says,
 * reduced to what the strip above the type box draws. Times are on one monotonic clock
 * (SystemClock.elapsedRealtime, as PlaybackState.lastPositionUpdateTime is).
 */
enum class Playback { PLAYING, PAUSED, STOPPED }

/** What the strip does when touched: its two glyph buttons, and the text (open the player). */
enum class MediaAction { PLAY_PAUSE, NEXT, OPEN }

data class Track(
    /** The session's token, as a string: tells two sessions of one app apart. */
    val id: String,
    val pkg: String,
    /** The player's app name (faint, after the artist). */
    val app: String,
    val title: String,
    val artist: String?,
    val playback: Playback,
    /** When the player last set its state: for a paused session, about when it paused. */
    val updatedAt: Long,
    val position: Long = 0,
    val speed: Float = 1f,
    /** Track length in ms; null or ≤ 0 when the player reports none (some podcasts): no rule then. */
    val duration: Long? = null,
)

/** 17A: a paused session stays on home this long after its pause, then hides. */
const val PAUSED_SHOWN_MS = 15 * 60_000L

/**
 * 17A: the playing session (the most recently updated if several play); else the most recently
 * paused one within [PAUSED_SHOWN_MS] of its pause; else nothing. Stopped sessions and sessions
 * without a title never show.
 */
fun pickTrack(tracks: List<Track>, now: Long): Track? {
    val shown = tracks.filter { it.title.isNotBlank() }
    shown.filter { it.playback == Playback.PLAYING }.maxByOrNull { it.updatedAt }?.let { return it }
    return shown
        .filter { it.playback == Playback.PAUSED && now - it.updatedAt in 0..PAUSED_SHOWN_MS }
        .maxByOrNull { it.updatedAt }
}

/** Position in the track as 0..1, moving on while it plays; null when the length is unknown. */
fun progress(t: Track, now: Long): Float? {
    val length = t.duration?.takeIf { it > 0 } ?: return null
    val at = if (t.playback == Playback.PLAYING) t.position + ((now - t.updatedAt).coerceAtLeast(0) * t.speed).toLong() else t.position
    return (at.toFloat() / length).coerceIn(0f, 1f)
}

/** The second line: "artist · app", or just the app when the player names no artist. */
fun subtitle(t: Track): Pair<String?, String> = t.artist?.takeIf { it.isNotBlank() } to t.app

/** When the strip must next be recomputed for a paused track to hide on time; null: no deadline. */
fun hideAt(t: Track?): Long? = t?.takeIf { it.playback == Playback.PAUSED }?.let { it.updatedAt + PAUSED_SHOWN_MS }
