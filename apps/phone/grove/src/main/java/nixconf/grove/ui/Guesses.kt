package nixconf.grove.ui

import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import nixconf.grove.DiaryLog
import nixconf.grove.Entry
import nixconf.grove.GroveServices
import nixconf.grove.journalDay
import nixconf.grove.needsUnlock
import nixconf.grove.sync.MoodGuess
import nixconf.grove.userMood

/** Analyses opened between two publishes, past the visible week. */
private const val GUESS_BATCH = 20

/**
 * One analysis already opened: [stamp] says which file it was (a newer one is read again),
 * [guess] is null when it holds none (remembered all the same, so it isn't opened again).
 */
data class LoadedGuess(val stamp: Long, val guess: MoodGuess?)

/** The guesses there are, by entry id. */
fun Map<String, LoadedGuess>.guessesOnly(): Map<String, MoodGuess> =
    mapNotNull { (id, loaded) -> loaded.guess?.let { id to it } }.toMap()

/**
 * The ids of [entries] that can show a guess (no user mood), in the order to open them: the
 * week strip's (the 7 days ending [today]) in one batch first, then the rest, newest first,
 * [size] at a time.
 */
fun guessBatches(entries: List<Entry>, today: LocalDate, size: Int = GUESS_BATCH): List<List<String>> {
    val from = today.minusDays(6)
    val (week, rest) = entries.filter { it.userMood == null }
        .sortedByDescending { it.recordedAt }
        .partition { e -> e.journalDay().let { it != null && it >= from && it <= today } }
    return (listOf(week) + rest.chunked(size)).filter { it.isNotEmpty() }.map { batch -> batch.map { it.id } }
}

/**
 * Opens, batch by batch, the analyses not in [loaded] or changed since ([stamp]; 0 = there is
 * none), and hands each batch's results to [publish]. A lock ([needsUnlock]) or [keepGoing]
 * turning false ends it there; what was already read is still published.
 */
suspend fun readGuesses(
    batches: List<List<String>>,
    loaded: Map<String, LoadedGuess>,
    stamp: (String) -> Long,
    read: (String) -> MoodGuess?,
    keepGoing: () -> Boolean = { true },
    publish: suspend (Map<String, LoadedGuess>) -> Unit,
) {
    for (batch in batches) {
        val found = LinkedHashMap<String, LoadedGuess>()
        var stop = false
        for (id in batch) {
            currentCoroutineContext().ensureActive()
            val now = stamp(id)
            if (now == 0L || loaded[id]?.stamp == now) continue
            if (!keepGoing()) {
                stop = true
                break
            }
            try {
                found[id] = LoadedGuess(now, read(id))
            } catch (e: Exception) {
                if (!needsUnlock(e)) throw e
                stop = true
                break
            }
        }
        if (found.isNotEmpty()) publish(found)
        if (stop) return
    }
}

/** [readGuesses] over the phone's analysis cache, off the main thread. Never throws (but for cancellation). */
suspend fun loadGuessBatches(
    app: GroveServices,
    batches: List<List<String>>,
    loaded: Map<String, LoadedGuess>,
    keepGoing: () -> Boolean = { true },
    publish: suspend (Map<String, LoadedGuess>) -> Unit,
) = withContext(Dispatchers.IO) {
    try {
        // Only asked for once something needs opening; a locked key ends the read like any lock.
        val privateKey by lazy { app.keys.privateKey() }
        readGuesses(batches, loaded, app.sync.analyses::stamp, { app.sync.analysis(it, privateKey)?.moodGuess }, keepGoing, publish)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DiaryLog.w("guesses unreadable: ${e.javaClass.simpleName}")
    }
}

/**
 * The cached mood guesses of [ids], by entry id, all at once. Pass only the entries with no
 * user mood (nobody else shows a guess): each one opened costs a key unwrap. Entries with no
 * cached analysis aren't read, one that won't open is left out, and a lock leaves what was
 * read before it. Decrypted: the caller drops it when the screen stops.
 */
suspend fun loadGuesses(app: GroveServices, ids: Collection<String>): Map<String, MoodGuess> {
    val found = HashMap<String, LoadedGuess>()
    loadGuessBatches(app, listOf(ids.toList()), emptyMap()) { found.putAll(it) }
    return found.guessesOnly()
}
