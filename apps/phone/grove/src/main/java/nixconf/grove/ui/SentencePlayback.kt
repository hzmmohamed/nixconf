package nixconf.grove.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.grove.DiaryLog
import nixconf.grove.GroveServices
import nixconf.grove.OpusPlayer

/**
 * Plays one of the user's sentences where it is listed (the Review's "play in place"), one at a
 * time: [play] opens that entry ([nixconf.grove.EntryStore.openForRead], so it needs the
 * unlocked key), starts at the sentence and pauses at its end. [playing] is the entry and
 * start being heard. [release] stops it; call it when the screen stops or goes. Decrypted
 * audio is only ever in the player, which goes with it.
 */
class SentencePlayback(private val app: GroveServices) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutablePlaying = MutableStateFlow<Pair<String, Long>?>(null)
    private val mutableError = MutableStateFlow<Throwable?>(null)
    private var player: OpusPlayer? = null
    private var job: Job? = null

    /** The entry id and start (ms) of what is playing, or null. */
    val playing: StateFlow<Pair<String, Long>?> = mutablePlaying.asStateFlow()

    /** Why the last [play] stopped short (a lock: [nixconf.grove.needsUnlock]); null on the next one. */
    val error: StateFlow<Throwable?> = mutableError.asStateFlow()

    /** Plays [entryId] from [startMs] to [endMs] (null: to the end), stopping whatever played before. */
    fun play(entryId: String, startMs: Long, endMs: Long?) {
        release()
        mutableError.value = null
        mutablePlaying.value = entryId to startMs
        job = scope.launch {
            var made: OpusPlayer? = null
            val opened = try {
                withContext(Dispatchers.IO) { OpusPlayer(app.store.openForRead(entryId, app.keys.privateKey())).also { made = it } }
            } catch (e: CancellationException) {
                // Released while it opened: the player made meanwhile goes too.
                made?.release()
                throw e
            } catch (e: Exception) {
                DiaryLog.w("sentence playback could not open: ${e.javaClass.simpleName}")
                mutableError.value = e
                mutablePlaying.value = null
                return@launch
            }
            player = opened
            opened.seekTo(startMs)
            opened.play()
            try {
                // Until the sentence ends, the recording ends (the player stops by itself), or it fails.
                combine(opened.positionMs, opened.playing, opened.error) { at, on, err -> Triple(at, on, err) }
                    .first { (at, on, err) -> err != null || !on || (endMs != null && at >= endMs) }
                    .third?.let { mutableError.value = it }
            } finally {
                if (player === opened) {
                    opened.release()
                    player = null
                    mutablePlaying.value = null
                }
            }
        }
    }

    /** Stops what is playing, if anything. It can [play] again afterwards. */
    fun release() {
        job?.cancel()
        job = null
        player?.release()
        player = null
        mutablePlaying.value = null
    }
}
