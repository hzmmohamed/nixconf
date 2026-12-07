package nixconf.phone.speak

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTest {
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Test
    fun plays_every_chunk_in_order_and_measures() = runBlocking {
        var now = 1_000L
        // Later chunks wait for the first play, so the fake clock reads 1100 there.
        val firstPlayed = CountDownLatch(1)
        val stats = speakChunks(
            chunks = listOf("a", "bb", "ccc"),
            sampleRate = 10,
            startedMs = 900,
            loadMs = 50,
            // Each chunk takes 100 ms of "synthesis" and gives 10 samples per letter (1 s per letter).
            synth = { text ->
                if (text != "a") firstPlayed.await(5, TimeUnit.SECONDS)
                now += 100
                FloatArray(10 * text.length)
            },
            play = {
                events += "play ${it.size}"
                firstPlayed.countDown()
            },
            clock = { now },
        )
        assertEquals(listOf("play 10", "play 20", "play 30"), events)
        assertEquals(3, stats.chunks)
        assertEquals(6.0, stats.audioSec, 1e-9)
        assertEquals(0.3 / 6.0, stats.rtf, 1e-9)
        assertEquals(50, stats.loadMs)
        // First chunk synthesized (100 ms) after 100 ms of waiting since the request.
        assertEquals(200, stats.firstAudioMs)
    }

    @Test
    fun next_chunk_is_synthesized_while_the_current_one_plays() = runBlocking {
        val secondSynthesized = CountDownLatch(1)
        speakChunks(
            chunks = listOf("one", "two"),
            sampleRate = 24_000,
            startedMs = 0,
            loadMs = 0,
            synth = { text ->
                events += "synth $text"
                if (text == "two") secondSynthesized.countDown()
                FloatArray(1)
            },
            play = {
                // The first chunk's playback only finishes once the second is ready.
                if (events.count { it.startsWith("play") } == 0) {
                    assertTrue(secondSynthesized.await(5, TimeUnit.SECONDS))
                }
                events += "play"
            },
        )
        assertEquals(listOf("synth one", "synth two", "play", "play"), events)
    }

    @Test
    fun cancel_stops_at_a_chunk_boundary() = runBlocking {
        val firstPlaying = CountDownLatch(1)
        val release = CountDownLatch(1)
        val job = async(Dispatchers.Default) {
            speakChunks(
                chunks = List(10) { "c$it" },
                sampleRate = 24_000,
                startedMs = 0,
                loadMs = 0,
                synth = { FloatArray(1) },
                play = {
                    events += "play"
                    firstPlaying.countDown()
                    release.await()
                },
            )
        }
        assertTrue(firstPlaying.await(5, TimeUnit.SECONDS))
        job.cancel()
        release.countDown()
        withTimeout(5_000) { runCatching { job.await() } }
        assertTrue(job.isCancelled)
        assertEquals(1, events.size)
    }

    @Test
    fun nothing_to_say() = runBlocking {
        val stats = speakChunks(emptyList(), 24_000, 0, 0, { FloatArray(0) }, { events += "play" })
        assertEquals(0, stats.chunks)
        assertEquals(0.0, stats.rtf, 0.0)
        assertTrue(events.isEmpty())
    }
}

class Pcm16Test {
    @Test
    fun floats_become_clamped_little_endian_shorts() {
        val pcm = toPcm16(floatArrayOf(0f, 1f, -1f, 2f, 0.5f))
        val shorts = (pcm.indices step 2).map { (pcm[it].toInt() and 0xff) or (pcm[it + 1].toInt() shl 8) }.map { it.toShort().toInt() }
        assertEquals(listOf(0, 32767, -32767, 32767, 16384), shorts)
    }
}
