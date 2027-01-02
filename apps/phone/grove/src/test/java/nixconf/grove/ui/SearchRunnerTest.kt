package nixconf.grove.ui

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import nixconf.grove.SearchFilters
import nixconf.grove.analysisOf
import nixconf.grove.sync.Analysis
import nixconf.grove.sync.MoodGuess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRunnerTest {
    /** The name [nixconf.grove.needsUnlock] looks for. */
    private class UserNotAuthenticatedException : Exception()

    private val found = SearchState.Empty(wordsOnly = false)
    private val other = SearchState.Empty(wordsOnly = true)

    @Test
    fun a_cancelled_search_whose_call_returns_late_leaves_the_next_one_searching() = runBlocking {
        val session = SearchSession()
        val failures = mutableListOf<Exception>()
        val runner = SearchRunner(this, session) { failures += it }
        val firstCalled = CountDownLatch(1)
        val firstReturns = CountDownLatch(1)
        val second = CompletableDeferred<SearchResult>()
        // A blocking call, as BrainSync.search is: it returns only after it was cancelled.
        val job1 = runner.search("الشقة", SearchFilters()) {
            withContext(Dispatchers.IO) {
                firstCalled.countDown()
                firstReturns.await(5, TimeUnit.SECONDS)
            }
            SearchResult(found, emptyMap())
        }!!
        withContext(Dispatchers.IO) { firstCalled.await(5, TimeUnit.SECONDS) }
        val job2 = runner.search("الكوربة", SearchFilters()) { second.await() }!!
        assertEquals(SearchState.Searching, session.state)
        firstReturns.countDown()
        job1.join()
        assertEquals(SearchState.Searching, session.state)
        assertEquals("", session.asked)
        second.complete(SearchResult(other, mapOf("e1" to MoodGuess(2))))
        job2.join()
        assertEquals(other, session.state)
        assertEquals("الكوربة", session.asked)
        assertEquals(mapOf("e1" to MoodGuess(2)), session.guesses)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun nothing_to_ask_is_idle_at_once() = runBlocking {
        val session = SearchSession()
        session.state = found
        val runner = SearchRunner(this, session) { }
        assertNull(runner.search("  ", SearchFilters(mood = 2)) { error("not asked") })
        assertEquals(SearchState.Idle, session.state)
    }

    @Test
    fun only_the_latest_search_reports_a_failure() = runBlocking {
        val session = SearchSession()
        val failures = mutableListOf<Exception>()
        val runner = SearchRunner(this, session) { failures += it }
        val gate = CompletableDeferred<Unit>()
        val job1 = runner.search("a", SearchFilters()) {
            gate.await()
            throw UserNotAuthenticatedException()
        }!!
        runner.search("b", SearchFilters()) { throw UserNotAuthenticatedException() }!!.join()
        assertEquals(1, failures.size)
        assertEquals(SearchState.Idle, session.state)
        gate.complete(Unit)
        job1.join()
        assertEquals(1, failures.size)
    }

    @Test
    fun cancel_stops_the_search_and_leaves_the_session() = runBlocking {
        val session = SearchSession()
        val runner = SearchRunner(this, session) { }
        val never = CompletableDeferred<SearchResult>()
        val job = runner.search("a", SearchFilters()) { never.await() }!!
        runner.cancel()
        job.join()
        assertEquals(SearchState.Searching, session.state)
        assertTrue(job.isCancelled)
    }

    @Test
    fun a_lock_keeps_what_was_read_and_skips_what_was() = runBlocking {
        val read = mutableListOf<String>()
        val published = LinkedHashMap<String, Analysis?>()
        val open: (String) -> Analysis? = { id ->
            read += id
            when (id) {
                "c" -> throw UserNotAuthenticatedException()
                "b" -> null
                else -> analysisOf()
            }
        }
        val lock = readAnalyses(listOf("a", "b", "c", "d"), { it in published }, open) { id, a -> published[id] = a }
        assertTrue(lock is UserNotAuthenticatedException)
        assertEquals(listOf("a", "b"), published.keys.toList())
        assertNull(published["b"])
        // Unlocked: it goes on from c, not again from a.
        read.clear()
        val done = readAnalyses(listOf("a", "b", "c", "d"), { it in published || it == "c" }, open) { id, a -> published[id] = a }
        assertNull(done)
        assertEquals(listOf("d"), read)
    }

    @Test
    fun cancelling_stops_between_two_analyses() = runBlocking {
        val published = mutableListOf<String>()
        val job = launch {
            readAnalyses(listOf("a", "b", "c"), { false }, { analysisOf() }) { id, _ ->
                published += id
                if (id == "a") this@launch.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            }
        }
        job.join()
        assertEquals(listOf("a"), published)
    }

    @Test
    fun callers_at_once_share_one_pass_and_a_lock_resumes_where_it_stopped() = runBlocking {
        val loader = AnalysisLoader(Dispatchers.IO)
        val reads = Collections.synchronizedList(mutableListOf<String>())
        val started = CountDownLatch(1)
        val go = CountDownLatch(1)
        var locked = true
        val open: (String) -> Analysis? = { id ->
            reads += id
            if (id == "a") {
                started.countDown()
                go.await(5, TimeUnit.SECONDS)
            }
            if (id == "c" && locked) throw UserNotAuthenticatedException()
            analysisOf(sourceEtag = id)
        }
        val ids = listOf("a", "b", "c", "d")
        val first = async { runCatching { loader.load(this@runBlocking, ids, open) } }
        withContext(Dispatchers.IO) { started.await(5, TimeUnit.SECONDS) }
        // Joins the running pass before it is let go.
        val second = async(start = CoroutineStart.UNDISPATCHED) { runCatching { loader.load(this@runBlocking, ids, open) } }
        go.countDown()
        assertTrue(first.await().exceptionOrNull() is UserNotAuthenticatedException)
        assertTrue(second.await().exceptionOrNull() is UserNotAuthenticatedException)
        assertEquals(listOf("a", "b", "c"), reads.toList())

        locked = false
        reads.clear()
        val all = loader.load(this, ids, open)
        assertEquals(listOf("c", "d"), reads.toList())
        assertEquals(setOf("a", "b", "c", "d"), all.keys)
        // Read, nothing opens again; cleared, all of it does.
        reads.clear()
        loader.load(this, ids, open)
        assertTrue(reads.isEmpty())
        loader.clear()
        loader.load(this, ids, open)
        assertEquals(ids, reads.toList())
    }

    @Test
    fun clearing_mid_pass_keeps_nothing_it_reads_after() = runBlocking {
        val loader = AnalysisLoader(Dispatchers.IO)
        val started = CountDownLatch(1)
        val go = CountDownLatch(1)
        val open: (String) -> Analysis? = { id ->
            if (id == "a") {
                started.countDown()
                go.await(5, TimeUnit.SECONDS)
            }
            analysisOf()
        }
        val pass = launch { runCatching { loader.load(this@runBlocking, listOf("a", "b"), open) } }
        withContext(Dispatchers.IO) { started.await(5, TimeUnit.SECONDS) }
        loader.clear()
        go.countDown()
        pass.cancelAndJoin()
        val reads = mutableListOf<String>()
        loader.load(this, listOf("a", "b")) { reads += it; analysisOf() }
        assertEquals(listOf("a", "b"), reads)
    }
}
