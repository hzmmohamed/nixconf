package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NowPlayingTest {
    private val min = 60_000L
    private val now = 100 * min

    private fun track(id: String, playback: Playback, updatedAt: Long, title: String = "Title $id") =
        Track(id, "pkg.$id", "App $id", title, "Artist", playback, updatedAt)

    @Test
    fun nothingWithoutSessions() = assertNull(pickTrack(emptyList(), now))

    @Test
    fun playingWinsOverAMoreRecentPause() {
        val playing = track("a", Playback.PLAYING, now - 30 * min)
        val paused = track("b", Playback.PAUSED, now - 1 * min)
        assertEquals(playing, pickTrack(listOf(paused, playing), now))
    }

    @Test
    fun severalPlayingTheMostRecentlyUpdated() {
        val old = track("a", Playback.PLAYING, now - 10 * min)
        val new = track("b", Playback.PLAYING, now - 1 * min)
        assertEquals(new, pickTrack(listOf(old, new), now))
    }

    @Test
    fun pausedShowsWithinFifteenMinutes() {
        val paused = track("a", Playback.PAUSED, now - 14 * min)
        assertEquals(paused, pickTrack(listOf(paused), now))
        // exactly at the limit: still shown
        val edge = track("b", Playback.PAUSED, now - PAUSED_SHOWN_MS)
        assertEquals(edge, pickTrack(listOf(edge), now))
    }

    @Test
    fun pausedHidesAfterFifteenMinutes() {
        assertNull(pickTrack(listOf(track("a", Playback.PAUSED, now - PAUSED_SHOWN_MS - 1)), now))
    }

    @Test
    fun mostRecentlyPausedWins() {
        val older = track("a", Playback.PAUSED, now - 10 * min)
        val newer = track("b", Playback.PAUSED, now - 2 * min)
        assertEquals(newer, pickTrack(listOf(older, newer), now))
    }

    @Test
    fun stoppedAndUntitledNeverShow() {
        assertNull(pickTrack(listOf(track("a", Playback.STOPPED, now)), now))
        assertNull(pickTrack(listOf(track("b", Playback.PLAYING, now, title = " ")), now))
        // an untitled playing session doesn't hide a titled paused one
        val paused = track("c", Playback.PAUSED, now - min)
        assertEquals(paused, pickTrack(listOf(track("d", Playback.PLAYING, now, title = ""), paused), now))
    }

    @Test
    fun pauseStampedInTheFutureIsIgnored() {
        // clock mismatch (a player using another clock): don't pin it on home forever
        assertNull(pickTrack(listOf(track("a", Playback.PAUSED, now + min)), now))
    }

    @Test
    fun progressMovesWhilePlaying() {
        val t = track("a", Playback.PLAYING, now - 10_000).copy(position = 20_000, duration = 100_000)
        assertEquals(0.3f, progress(t, now)!!, 0.0001f)
        assertEquals(0.4f, progress(t.copy(speed = 2f), now)!!, 0.0001f)
    }

    @Test
    fun progressHoldsWhilePaused() {
        val t = track("a", Playback.PAUSED, now - 10_000).copy(position = 20_000, duration = 100_000)
        assertEquals(0.2f, progress(t, now)!!, 0.0001f)
    }

    @Test
    fun progressClampsAndNeedsALength() {
        val t = track("a", Playback.PLAYING, now - 1_000_000).copy(position = 0, duration = 100_000)
        assertEquals(1f, progress(t, now)!!, 0f)
        assertNull(progress(t.copy(duration = null), now))
        assertNull(progress(t.copy(duration = 0), now))
    }

    @Test
    fun subtitleDropsAMissingArtist() {
        val t = track("a", Playback.PLAYING, now)
        assertEquals("Artist" to "App a", subtitle(t))
        assertEquals(null to "App a", subtitle(t.copy(artist = "")))
    }

    @Test
    fun hideDeadlineOnlyForPaused() {
        assertEquals(now + PAUSED_SHOWN_MS, hideAt(track("a", Playback.PAUSED, now)))
        assertNull(hideAt(track("a", Playback.PLAYING, now)))
        assertNull(hideAt(null))
    }
}
