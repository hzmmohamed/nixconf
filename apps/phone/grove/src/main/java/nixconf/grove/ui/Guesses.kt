package nixconf.grove.ui

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import nixconf.grove.DiaryLog
import nixconf.grove.GroveServices
import nixconf.grove.needsUnlock
import nixconf.grove.sync.MoodGuess

/**
 * The cached mood guesses of [ids], by entry id, opened off the main thread. Pass only the
 * entries with no user mood (nobody else shows a guess): each one opened costs a key unwrap.
 * Entries with no cached analysis aren't read, one that won't open is left out, and a locked
 * diary gives an empty map. Decrypted: the caller drops it when the screen stops.
 */
suspend fun loadGuesses(app: GroveServices, ids: Collection<String>): Map<String, MoodGuess> = withContext(Dispatchers.IO) {
    try {
        val cached = ids.filter { app.sync.analyses.has(it) }
        if (cached.isEmpty()) return@withContext emptyMap()
        val privateKey = app.keys.privateKey()
        buildMap {
            for (id in cached) {
                coroutineContext.ensureActive()
                app.sync.analysis(id, privateKey)?.moodGuess?.let { put(id, it) }
            }
        }
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        if (!needsUnlock(e)) DiaryLog.w("guesses unreadable: ${e.javaClass.simpleName}")
        emptyMap()
    }
}
