package nixconf.grove

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import nixconf.grove.sync.MoodGuess
import nixconf.grove.ui.LoadedGuess
import nixconf.grove.ui.guessBatches
import nixconf.grove.ui.guessesOnly
import nixconf.grove.ui.readGuesses
import org.junit.Assert.assertEquals
import org.junit.Test

class GuessesTest {
    private val today = LocalDate.of(2026, 12, 27)

    /** Stands in for the Keystore's: a lock is told by the class's name. */
    private class UserNotAuthenticatedException : Exception()

    private class Run(
        val read: MutableList<String> = mutableListOf(),
        val published: MutableList<Map<String, LoadedGuess>> = mutableListOf(),
    )

    private fun run(
        batches: List<List<String>>,
        loaded: Map<String, LoadedGuess> = emptyMap(),
        stamps: (String) -> Long = { 1 },
        keepGoing: () -> Boolean = { true },
        guess: (String) -> MoodGuess? = { MoodGuess(3) },
    ) = Run().also { run ->
        runBlocking {
            readGuesses(batches, loaded, stamps, { run.read += it; guess(it) }, keepGoing) { run.published += it }
        }
    }

    @Test
    fun this_week_comes_first_then_the_rest_newest_first_in_batches() {
        val old = entryOn(today.minusDays(30))
        val older = entryOn(today.minusDays(60))
        val weekStart = entryOn(today.minusDays(6))
        val now = entryOn(today)
        val lastWeek = entryOn(today.minusDays(7))
        val batches = guessBatches(listOf(older, now, old, weekStart, lastWeek), today, size = 2)
        assertEquals(listOf(listOf(now.id, weekStart.id), listOf(lastWeek.id, old.id), listOf(older.id)), batches)
    }

    @Test
    fun entries_with_a_user_mood_are_never_read() {
        val tapped = entryOn(today, scale = 2)
        val worded = entryOn(today, words = listOf("calm"))
        val untapped = entryOn(today)
        assertEquals(listOf(listOf(untapped.id)), guessBatches(listOf(tapped, worded, untapped), today))
    }

    @Test
    fun loaded_ids_are_skipped_unless_their_analysis_changed() {
        val loaded = mapOf("same" to LoadedGuess(1, MoodGuess(1)), "changed" to LoadedGuess(1, MoodGuess(1)))
        val run = run(
            listOf(listOf("same", "changed", "new", "none")),
            loaded,
            stamps = { mapOf("same" to 1L, "changed" to 2L, "new" to 1L)[it] ?: 0 },
        )
        assertEquals(listOf("changed", "new"), run.read)
        assertEquals(LoadedGuess(2, MoodGuess(3)), run.published.single()["changed"])
    }

    @Test
    fun an_analysis_without_a_guess_is_remembered_and_drops_the_old_guess() {
        val loaded = mapOf("a" to LoadedGuess(1, MoodGuess(1)))
        val run = run(listOf(listOf("a")), loaded, stamps = { 2 }, guess = { null })
        assertEquals(emptyMap<String, MoodGuess>(), (loaded + run.published.single()).guessesOnly())
        assertEquals(emptyList<String>(), run(listOf(listOf("a")), loaded + run.published.single(), stamps = { 2 }).read)
    }

    @Test
    fun each_batch_is_published_as_it_is_read() {
        val run = run(listOf(listOf("a", "b"), emptyList(), listOf("c")))
        assertEquals(listOf(setOf("a", "b"), setOf("c")), run.published.map { it.keys })
    }

    @Test
    fun a_lock_part_way_keeps_what_was_read() {
        val run = run(listOf(listOf("a"), listOf("b", "c", "d"), listOf("e")), guess = {
            if (it == "c") throw UserNotAuthenticatedException()
            MoodGuess(4)
        })
        assertEquals(listOf(setOf("a"), setOf("b")), run.published.map { it.keys })
        assertEquals(listOf("a", "b", "c"), run.read)
    }

    @Test
    fun a_stopped_screen_reads_no_more() {
        var left = 1
        val run = run(listOf(listOf("a", "b"), listOf("c")), keepGoing = { left-- > 0 })
        assertEquals(listOf("a"), run.read)
    }
}
