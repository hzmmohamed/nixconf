package nixconf.grove.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import nixconf.grove.SearchFilters
import nixconf.grove.needsUnlock
import nixconf.grove.sync.Analysis
import nixconf.grove.sync.MoodGuess

// Search's coroutines, apart from Compose so they run in JVM tests: one search at a time
// ([SearchRunner]) and one pass over the analysis cache at a time ([AnalysisLoader]).

/** What one search found: the state to show and the mood guesses of the entries in it. */
data class SearchResult(val state: SearchState, val guesses: Map<String, MoodGuess>)

/**
 * Runs searches in [scope], one at a time: a new one cancels the last, and only the latest
 * ever writes [session] (a cancelled one whose blocking call still returns touches nothing).
 * [onFailure] hears what the latest one threw (a lock, when the caches stop opening).
 */
internal class SearchRunner(
    private val scope: CoroutineScope,
    private val session: SearchSession,
    private val onFailure: (Exception) -> Unit,
) {
    private var current: Job? = null

    /**
     * Searches [q] under [f] with [work]: Searching until it answers. With no words and no
     * person or place there is nothing to ask, so it is Idle at once (and null comes back).
     */
    fun search(q: String, f: SearchFilters, work: suspend () -> SearchResult): Job? {
        current?.cancel()
        current = null
        if (q.isBlank() && f.person == null && f.place == null) {
            session.state = searchState(q, f, null, emptyList())
            session.asked = q
            return null
        }
        session.state = SearchState.Searching
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val me = currentCoroutineContext()[Job]
            try {
                val result = work()
                if (current === me) {
                    session.state = result.state
                    session.guesses = result.guesses
                    session.asked = q
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (current === me) {
                    session.state = SearchState.Idle
                    onFailure(e)
                }
            } finally {
                if (current === me) current = null
            }
        }
        current = job
        job.start()
        return job
    }

    /** Stops the running search, leaving [session] as it is (the caller clears it). */
    fun cancel() {
        current?.cancel()
        current = null
    }
}

/**
 * Reads the analyses of [ids] not [isRead] yet, one at a time, handing each to [publish] (null:
 * there is none). Cancellation stops it between two. A lock ([needsUnlock]) ends it there and is
 * returned, so what was read stays; null when all are read. Anything else is thrown.
 */
internal suspend fun readAnalyses(
    ids: List<String>,
    isRead: (String) -> Boolean,
    read: (String) -> Analysis?,
    publish: (String, Analysis?) -> Unit,
): Exception? {
    for (id in ids) {
        currentCoroutineContext().ensureActive()
        if (isRead(id)) continue
        val analysis = try {
            read(id)
        } catch (e: Exception) {
            if (needsUnlock(e)) return e
            throw e
        }
        publish(id, analysis)
    }
    return null
}

/**
 * Every cached analysis of a set of entries, read once ([readAnalyses] off the main thread) and
 * kept: a pass that a lock or a cancellation ends keeps what it read, and the next goes on
 * from there. Callers at the same time share one pass. [clear] drops it all (decrypted).
 */
internal class AnalysisLoader(private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val lock = Any()
    private val found = HashMap<String, Analysis>()
    private val seen = HashSet<String>()
    private var generation = 0
    private var pass: Deferred<Exception?>? = null

    /**
     * The analyses of [ids], once all are read; [read] opens one (it may throw a lock). The pass
     * runs in [scope]; one already running is joined. Throws the lock that ended a pass.
     */
    suspend fun load(scope: CoroutineScope, ids: List<String>, read: (String) -> Analysis?): Map<String, Analysis> {
        while (true) {
            val running = synchronized(lock) {
                if (ids.all { it in seen }) return ids.toSet().let { wanted -> found.filterKeys { it in wanted } }
                pass?.takeIf { it.isActive } ?: start(scope, ids, read).also { pass = it }
            }
            running.await()?.let { throw it }
        }
    }

    private fun start(scope: CoroutineScope, ids: List<String>, read: (String) -> Analysis?): Deferred<Exception?> {
        val mine = generation
        return scope.async(dispatcher) {
            // Returned, not thrown: a failed pass must not cancel the screen's scope with it.
            try {
                readAnalysesInto(ids, read, mine)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
        }
    }

    private suspend fun readAnalysesInto(ids: List<String>, read: (String) -> Analysis?, mine: Int): Exception? =
        readAnalyses(
            ids,
            isRead = { synchronized(lock) { it in seen } },
            read = read,
            publish = { id, analysis ->
                synchronized(lock) {
                    // Cleared meanwhile: nothing goes back in.
                    if (generation == mine) {
                        analysis?.let { found[id] = it }
                        seen.add(id)
                    }
                }
            },
        )

    fun clear() {
        synchronized(lock) {
            pass?.cancel()
            pass = null
            found.clear()
            seen.clear()
            generation++
        }
    }
}
