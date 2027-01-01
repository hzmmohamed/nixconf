package nixconf.grove

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import nixconf.core.audio.PcmSink
import nixconf.core.audio.AudioSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A FileOutputStream that throws on its [failOnCall]-th raw write() call; see EntryStoreTest for the raw-write accounting. */
private class DiaryFailingAfterWrites(file: File, private val failOnCall: Int) : FileOutputStream(file) {
    private var calls = 0

    override fun write(b: ByteArray, off: Int, len: Int) {
        calls++
        if (calls == failOnCall) throw IOException("injected failure (test)")
        super.write(b, off, len)
    }

    override fun write(b: ByteArray) = write(b, 0, b.size)
}

/**
 * Drives a [PcmSink] the way Recorder's loop does, but synchronously and on
 * the test's own schedule: [push] feeds [samples] in [chunk]-sized reads,
 * calling [PcmSink.flush] every [flushEvery] samples (stopping early if
 * [stop] was called meanwhile, as a real recording thread would see
 * `running` go false).
 */
private class FakeAudioSource : AudioSource {
    override val level = MutableStateFlow(0f)
    override var onLost: (() -> Unit)? = null
    private var sink: PcmSink? = null
    var running = false

    override fun start(out: PcmSink, tap: ((ShortArray, Int) -> Unit)?) {
        sink = out
        running = true
    }

    override fun stop() {
        running = false
    }

    fun push(samples: ShortArray, chunk: Int, flushEvery: Int) {
        val out = sink ?: return
        var pos = 0
        var sinceFlush = 0
        while (pos < samples.size && running) {
            val n = minOf(chunk, samples.size - pos)
            out.write(samples.copyOfRange(pos, pos + n), n)
            pos += n
            sinceFlush += n
            if (sinceFlush >= flushEvery) {
                out.flush()
                sinceFlush = 0
            }
        }
    }
}

/**
 * Like [FakeAudioSource], but [start] itself runs the whole push-and-flush loop
 * synchronously (as Recorder's own thread would, start to finish) instead of waiting
 * for a separate call - so a failure DiaryRecording reports from inside [PcmSink.flush]
 * (storage full mid-recording) happens on this "recorder thread" stack, the same way it
 * would on a device, including the reentrant [AudioSource.stop] that follows.
 */
private class SelfFlushingAudioSource(private val samples: ShortArray, private val chunk: Int, private val flushEvery: Int) : AudioSource {
    override val level = MutableStateFlow(0f)
    var running = false

    override fun start(out: PcmSink, tap: ((ShortArray, Int) -> Unit)?) {
        running = true
        var pos = 0
        var sinceFlush = 0
        while (pos < samples.size && running) {
            val n = minOf(chunk, samples.size - pos)
            out.write(samples.copyOfRange(pos, pos + n), n)
            pos += n
            sinceFlush += n
            if (sinceFlush >= flushEvery) {
                out.flush()
                sinceFlush = 0
            }
        }
    }

    override fun stop() {
        running = false
    }
}

/**
 * Models the real Recorder's opening window: [start] blocks (the microphone still opening)
 * until [release] is counted down, and a [stop] before [start] has returned does nothing -
 * Recorder.stop() sees `record == null` then. That is the window where a Stop used to be
 * swallowed and leave the microphone open for the rest of the process.
 */
private class SlowOpeningAudioSource : AudioSource {
    override val level = MutableStateFlow(0f)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)

    @Volatile var running = false

    override fun start(out: PcmSink, tap: ((ShortArray, Int) -> Unit)?) {
        entered.countDown()
        release.await(5, TimeUnit.SECONDS)
        running = true
    }

    override fun stop() {
        running = false
    }
}

/** Counts [stop] calls; [onStop] (run once, from inside the first [stop]) lets a test land a second Stop mid-stop. */
private class ReentrantStopAudioSource : AudioSource {
    override val level = MutableStateFlow(0f)
    var running = false
    var stopCalls = 0
    var onStop: (() -> Unit)? = null

    override fun start(out: PcmSink, tap: ((ShortArray, Int) -> Unit)?) {
        running = true
    }

    override fun stop() {
        stopCalls++
        running = false
        onStop?.also { onStop = null }?.invoke()
    }
}

/** Runs [onStart] / [onStop] (once each) from inside [start] / [stop]: lands a tap mid-pause or mid-resume. */
private class HookAudioSource : AudioSource {
    override val level = MutableStateFlow(0f)
    override var onLost: (() -> Unit)? = null
    private var sink: PcmSink? = null
    var running = false
    var onStart: (() -> Unit)? = null
    var onStop: (() -> Unit)? = null

    override fun start(out: PcmSink, tap: ((ShortArray, Int) -> Unit)?) {
        sink = out
        running = true
        onStart?.also { onStart = null }?.invoke()
    }

    override fun stop() {
        running = false
        onStop?.also { onStop = null }?.invoke()
    }

    fun push(samples: ShortArray) {
        sink?.write(samples, samples.size)
    }
}

/** Wraps a real [AudioEncoder] but counts [close] (and [drain]) calls - used to assert an encoder is closed (drained) exactly once. */
private class CountingCloseEncoder(private val delegate: AudioEncoder = PcmPassthrough()) : AudioEncoder {
    var closeCalls = 0
    var drainCalls = 0
    override val codec get() = delegate.codec
    override val config get() = delegate.config
    override fun encode(samples: ShortArray, n: Int) = delegate.encode(samples, n)
    override fun drain(): List<ByteArray> {
        drainCalls++
        return delegate.drain()
    }
    override fun close() {
        closeCalls++
        delegate.close()
    }
}

/** An encoder that always blows up: simulates MediaCodec dying mid-recording (IllegalStateException/CodecException). */
private class ThrowingEncoder : AudioEncoder {
    override val codec = Codec.pcm_s16le
    override val config: ByteArray? = null
    override fun encode(samples: ShortArray, n: Int): List<ByteArray> = throw IllegalStateException("codec died (test)")
    override fun drain(): List<ByteArray> = emptyList()
    override fun close() = Unit
}

/** Like [ThrowingEncoder], but close() blows up too - fail()'s own cleanup must not let that escape or skip reporting Failed. */
private class CloseThrowingEncoder : AudioEncoder {
    override val codec = Codec.pcm_s16le
    override val config: ByteArray? = null
    override fun encode(samples: ShortArray, n: Int): List<ByteArray> = throw IllegalStateException("codec died (test)")
    override fun drain(): List<ByteArray> = emptyList()
    override fun close(): Unit = throw IllegalStateException("close also failed (test)")
}

/** A working encoder whose drain() blows up: a Stop's last step failing. */
private class DrainThrowingEncoder(private val delegate: AudioEncoder = PcmPassthrough()) : AudioEncoder {
    override val codec get() = delegate.codec
    override val config get() = delegate.config
    override fun encode(samples: ShortArray, n: Int) = delegate.encode(samples, n)
    override fun drain(): List<ByteArray> = throw IllegalStateException("drain failed (test)")
    override fun close() = delegate.close()
}

class DiaryRecordingTest {
    companion object {
        private lateinit var device: KeyPair

        @BeforeClass
        @JvmStatic
        fun generateKeys() {
            val gen = KeyPairGenerator.getInstance("RSA")
            gen.initialize(2048) // production uses 3072; 2048 keeps the suite fast
            device = gen.genKeyPair()
        }
    }

    @get:Rule val tmp = TemporaryFolder()

    // android.util.Log is a stub on the JVM test runner ("not mocked"); DiaryRecording logs
    // through DiaryLog instead, so tests replace its sink rather than touch the real Log.
    @Before
    fun silenceDiaryLog() {
        DiaryLog.sink = { _, _ -> }
    }

    private val now = 1_795_000_000_000L
    private val sampleRate = 16000

    // A deterministic, non-silent tone: easy to compare byte for byte.
    private fun sine(n: Int) = ShortArray(n) { i -> (sin(2 * PI * 440 * i / sampleRate) * 10000).toInt().toShort() }
    private val samples = sine(3 * sampleRate) // 3 s

    private fun newStore() = EntryStore(tmp.root, { listOf(Recipient("device:diary-device-v1", device.public)) }, { now }, resumeKeys = InMemoryResumeKeys())

    private fun toBytes(s: ShortArray): ByteArray {
        val buf = ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.asShortBuffer().put(s)
        return buf.array()
    }

    private fun framesOf(store: EntryStore, id: String): List<ByteArray> =
        store.openForRead(id, device.private).useAudioFrames { seq -> seq.toList() }

    @Test
    fun records_flushes_and_saves() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()

        val state = rec.state.value
        assertTrue(state is RecState.Saved)
        val saved = state as RecState.Saved
        assertEquals(3000L, saved.durationMs)

        val listed = store.list(device.private)
        assertEquals(1, listed.size)
        assertEquals(saved.entryId, listed[0].id)
        assertEquals(State.Done, listed[0].entry!!.state)
        assertEquals(3000L, listed[0].entry!!.durationMs)

        val concatenated = ByteArrayOutputStream().apply { framesOf(store, saved.entryId).forEach { write(it) } }.toByteArray()
        assertArrayEquals(toBytes(samples), concatenated)
    }

    @Test
    fun saved_entry_carries_its_levels() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        // 1 s of silence, then 1 s at full scale: 100 ms buckets, the second half loud.
        audio.push(ShortArray(sampleRate) + ShortArray(sampleRate) { Short.MAX_VALUE }, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()

        val levels = store.list(device.private).single().entry!!.levels
        assertEquals(List(10) { 0 } + List(10) { 100 }, levels)
    }

    @Test
    fun flush_writes_one_frame_per_interval() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, flushMs = 2000, now = { now })

        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate) // flush at 2 s, DiaryRecording seals the last 1 s at stop
        rec.stop()

        val id = (rec.state.value as RecState.Saved).entryId
        assertEquals(2, framesOf(store, id).size)
    }

    @Test
    fun sink_failure_stops_and_reports() {
        val store = newStore()
        // 1st appendAudio (header + frame-0 len/ct: calls 1-3) succeeds; the 2nd's
        // first raw write (frame-1's length prefix, call 4) fails.
        store.openAudioStream = { f, _ -> DiaryFailingAfterWrites(f, failOnCall = 4) }
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, flushMs = 2000, now = { now })

        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop() // the 2nd appendAudio call (sealing the last 1 s) is where the injected failure hits

        val state = rec.state.value
        assertTrue(state is RecState.Failed)
        val failed = state as RecState.Failed
        assertEquals("Storage is full: the recording was saved up to here", failed.message)
        assertFalse(audio.running)

        val frames = framesOf(store, failed.entryId!!)
        assertEquals(1, frames.size)
        assertArrayEquals(toBytes(samples.copyOfRange(0, 2 * sampleRate)), frames[0])
    }

    @Test
    fun start_twice_is_ignored() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        rec.start() // ignored: already recording
        assertEquals(id, (rec.state.value as RecState.Recording).entryId)

        rec.stop()
        assertEquals(1, store.list(device.private).size)
    }

    @Test
    fun two_recordings_in_a_row() {
        // R26 fix: state never used to return to Idle (it goes Saved/Failed instead), so a UI
        // that only re-triggered start() while state read Idle could never record a second
        // entry in the same process. start() itself must still accept a second attempt once
        // the first one is Saved - not just while Idle.
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()
        val firstId = (rec.state.value as RecState.Saved).entryId

        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()
        val secondState = rec.state.value
        assertTrue(secondState is RecState.Saved)
        val secondId = (secondState as RecState.Saved).entryId

        assertFalse(firstId == secondId)
        assertEquals(2, store.list(device.private).size)
    }

    @Test
    fun begin_twice_is_refused() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        assertTrue(rec.begin())
        assertTrue(rec.state.value is RecState.Starting)
        assertFalse(rec.begin()) // already Starting: refused, no second claim

        // start() still completes the attempt begin() claimed.
        rec.start()
        assertTrue(rec.state.value is RecState.Recording)
    }

    @Test
    fun second_start_for_same_claim_is_ignored() {
        // The reentrant call below happens from inside the encoder factory - i.e. while the
        // *first* start() is still mid-flight, before store.create() has even run, so the
        // shared state is genuinely still Starting (claimStarted already set) for *both*
        // calls - not after the first has already reached Recording, which wouldn't exercise
        // claimStarted at all (the pre-existing is-Recording-> false branch would catch it).
        val store = newStore()
        val audio = FakeAudioSource()
        var reentered = false
        lateinit var rec: DiaryRecording
        rec = DiaryRecording(
            store,
            audio,
            {
                if (!reentered) {
                    reentered = true
                    rec.start() // reentrant: state is still Starting, claimStarted is already true
                }
                PcmPassthrough()
            },
            { "Africa/Cairo" },
            now = { now },
        )

        assertTrue(rec.begin())
        rec.start()

        assertTrue(rec.state.value is RecState.Recording)
        rec.stop()
        assertEquals(1, store.list(device.private).size)
    }

    @Test
    fun stop_during_starting_stops_once_recording() {
        // A Stop tap that lands while still Starting (no entry to seal yet) must not be
        // dropped on the floor - it is honoured as soon as start() reaches Recording.
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        assertTrue(rec.begin())
        assertTrue(rec.state.value is RecState.Starting)
        rec.stop() // too early: queued, not a no-op forever
        assertTrue(rec.state.value is RecState.Starting) // unchanged so far

        rec.start() // reaches Recording, then immediately honours the queued stop

        val state = rec.state.value
        assertTrue(state is RecState.Saved)
        assertEquals(0L, (state as RecState.Saved).durationMs)
        assertEquals(1, store.list(device.private).size)
    }

    @Test
    fun cancel_deletes_the_entry() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.cancel()

        assertEquals(RecState.Discarded(id), rec.state.value)
        assertFalse(audio.running)
        assertTrue(store.list(device.private).isEmpty())
        assertFalse(rec.updateLast { it }) // nothing left for a wrap-up to write to
    }

    @Test
    fun paper_recording_makes_a_paper_entry() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        assertTrue(rec.begin(RecTarget.NewPaper))
        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()

        val id = (rec.state.value as RecState.Saved).entryId
        val entry = store.openForRead(id, device.private).entry
        assertEquals(Kind.paper, entry.kind)
        assertEquals(null, entry.writtenOn)
        // The next plain begin() records a spoken entry again.
        assertTrue(rec.begin())
        rec.start()
        rec.stop()
        val next = (rec.state.value as RecState.Saved).entryId
        assertEquals(Kind.spoken, store.openForRead(next, device.private).entry.kind)
    }

    @Test
    fun a_review_recording_is_spoken_and_about_the_week() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        val week = About.Range("2026-12-21", "2026-12-27")

        assertTrue(rec.begin(RecTarget.Review(week)))
        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()

        val id = (rec.state.value as RecState.Saved).entryId
        val entry = store.openForRead(id, device.private).entry
        assertEquals(Kind.spoken, entry.kind)
        assertEquals(week, entry.about)
        assertEquals(3000L, entry.durationMs)
        // The next plain begin() records an entry about its own day again.
        assertTrue(rec.begin())
        rec.start()
        rec.stop()
        assertEquals(null, store.openForRead((rec.state.value as RecState.Saved).entryId, device.private).entry.about)
    }

    @Test
    fun paper_recording_goes_into_the_photos_entry() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        val paper = store.create(Kind.paper, Codec.opus, "Africa/Cairo", active = false, state = State.Done)
        paper.addPhoto(byteArrayOf(1, 2, 3), PhotoRole.page, PhotoSource.camera, 10, 20, null)

        assertTrue(rec.begin(RecTarget.Into(paper)))
        rec.start()
        assertEquals(paper.entry.id, (rec.state.value as RecState.Recording).entryId)
        assertEquals(paper.entry.id, store.activeId)
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()

        assertEquals(RecState.Saved(paper.entry.id, 3000), rec.state.value)
        val listed = store.list(device.private).map { it.entry!! }
        assertEquals(listOf(paper.entry.id), listed.map { it.id })
        val entry = listed.single()
        assertEquals(State.Done, entry.state)
        assertEquals(Codec.pcm_s16le, entry.codec) // the encoder's, not the placeholder's
        assertEquals(1, entry.photos.size)
        assertArrayEquals(toBytes(samples), framesOf(store, entry.id).fold(ByteArray(0)) { a, b -> a + b })
    }

    @Test
    fun cancel_into_a_photos_entry_keeps_it_without_audio() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        val paper = store.create(Kind.paper, Codec.opus, "Africa/Cairo", active = false, state = State.Done)
        paper.addPhoto(byteArrayOf(1, 2, 3), PhotoRole.page, PhotoSource.camera, 10, 20, null)

        assertTrue(rec.begin(RecTarget.Into(paper)))
        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.mark()
        // As the audio goes: still the active entry (sync skips it), never finished with its
        // audio on disk.
        var seen: Pair<String?, State>? = null
        store.afterAudioDelete = { seen = store.activeId to store.openForRead(it, device.private).entry.state }
        rec.cancel()

        assertEquals(paper.entry.id to State.Recording, seen)
        assertEquals(null, store.activeId)

        assertEquals(RecState.Discarded(paper.entry.id, kept = true), rec.state.value)
        val entry = store.openForRead(paper.entry.id, device.private).entry
        assertEquals(State.Done, entry.state)
        assertEquals(0L, entry.durationMs)
        assertEquals(emptyList<Long>(), entry.marks)
        assertEquals(1, entry.photos.size)
        assertEquals(emptyList<ByteArray>(), framesOf(store, entry.id))
    }

    @Test
    fun a_failed_audio_drop_keeps_the_photos_entry() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        val paper = store.create(Kind.paper, Codec.opus, "Africa/Cairo", active = false, state = State.Done)
        val photo = paper.addPhoto(byteArrayOf(1, 2, 3), PhotoRole.page, PhotoSource.camera, 10, 20, null)
        val id = paper.entry.id

        assertTrue(rec.begin(RecTarget.Into(paper)))
        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        // The audio file is gone, then the meta write saying so fails.
        store.afterAudioDelete = { throw IOException("meta write fails (test)") }
        rec.cancel()

        val state = rec.state.value
        assertTrue("not Discarded: $state", state is RecState.Failed)
        assertEquals(FailReason.Cancel, (state as RecState.Failed).reason)
        assertEquals(id, state.entryId)
        assertEquals(null, store.activeId)
        // Kept: the entry, its photo listed and readable; no audio file posing as the recording.
        val dir = File(tmp.root, id)
        assertTrue(dir.isDirectory)
        assertFalse(File(dir, "audio.pdy").exists())
        val listed = store.list(device.private).single { it.id == id }.entry!!
        assertEquals(listOf(photo.id), listed.photos.map { it.id })
        assertEquals(State.Interrupted, listed.state) // the normal recovery for a recording with no writer
        assertArrayEquals(byteArrayOf(1, 2, 3), store.openForRead(id, device.private).readPhoto(photo.id))
        assertEquals(emptyList<ByteArray>(), framesOf(store, id))
    }

    @Test
    fun cancel_into_a_photos_entry_drops_the_audio_even_if_the_drain_fails() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { DrainThrowingEncoder() }, { "Africa/Cairo" }, now = { now })
        val paper = store.create(Kind.paper, Codec.opus, "Africa/Cairo", active = false, state = State.Done)
        paper.addPhoto(byteArrayOf(1, 2, 3), PhotoRole.page, PhotoSource.camera, 10, 20, null)

        assertTrue(rec.begin(RecTarget.Into(paper)))
        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.cancel()

        // A cancelled reading needs no tail: never Failed into a Done entry with the audio.
        assertEquals(RecState.Discarded(paper.entry.id, kept = true), rec.state.value)
        assertEquals(null, store.activeId)
        val entry = store.openForRead(paper.entry.id, device.private).entry
        assertEquals(State.Done, entry.state)
        assertEquals(0L, entry.durationMs)
        assertEquals(emptyList<ByteArray>(), framesOf(store, entry.id))
    }

    @Test
    fun cancel_does_not_drain_the_encoder() {
        val store = newStore()
        val audio = FakeAudioSource()
        val enc = CountingCloseEncoder()
        val rec = DiaryRecording(store, audio, { enc }, { "Africa/Cairo" }, now = { now })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.cancel()

        assertEquals(RecState.Discarded(id), rec.state.value)
        assertEquals(0, enc.drainCalls)
        assertEquals(1, enc.closeCalls)
    }

    @Test
    fun a_cancelled_entry_goes_while_it_is_still_the_active_one() {
        for (target in listOf(RecTarget.Spoken, RecTarget.NewPaper, RecTarget.Review(About.Range("2026-12-21", "2026-12-27")))) {
            val store = newStore()
            val audio = FakeAudioSource()
            val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

            assertTrue(rec.begin(target))
            rec.start()
            val id = (rec.state.value as RecState.Recording).entryId
            audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
            // As it is deleted: still the active entry (sync skips it), never finished first.
            var seen: Pair<String?, State>? = null
            store.beforeEntryDelete = { seen = store.activeId to store.openForRead(it, device.private).entry.state }
            rec.cancel()

            assertEquals(id to State.Recording, seen)
            assertEquals(RecState.Discarded(id), rec.state.value)
            assertEquals(null, store.activeId)
            assertFalse(File(tmp.root, id).exists())
        }
    }

    @Test
    fun a_cancelled_entry_that_cannot_be_deleted_is_saved_after_all() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        store.beforeEntryDelete = { throw IOException("cannot delete (test)") }
        rec.cancel()

        val state = rec.state.value
        assertTrue("not Saved: $state", state is RecState.Saved)
        assertEquals(id, (state as RecState.Saved).entryId)
        assertEquals(null, store.activeId)
        assertEquals(State.Done, store.openForRead(id, device.private).entry.state)
    }

    @Test
    fun cancel_during_starting_deletes_once_recording() {
        val store = newStore()
        val rec = DiaryRecording(store, FakeAudioSource(), { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        assertTrue(rec.begin())
        rec.cancel() // queued like a Stop
        rec.start()

        assertTrue(rec.state.value is RecState.Discarded)
        assertTrue(store.list(device.private).isEmpty())
    }

    @Test
    fun cancel_is_a_no_op_when_nothing_records_and_does_not_leak_into_the_next_entry() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.cancel() // Idle: nothing to cancel
        assertEquals(RecState.Idle, rec.state.value)

        rec.start()
        rec.cancel()
        assertTrue(rec.state.value is RecState.Discarded)

        assertTrue(rec.begin()) // the next recording is saved as usual
        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()
        assertTrue(rec.state.value is RecState.Saved)
        assertEquals(1, store.list(device.private).size)
    }

    @Test
    fun flush_failure_on_recorder_thread_closes_encoder() {
        val store = newStore()
        // 1st appendAudio (header + frame-0: calls 1-3, at the 2 s flush) succeeds; the
        // 2nd appendAudio's first raw write (frame-1's length prefix, call 4, at the
        // 4 s flush - still inside SelfFlushingAudioSource.start()) fails.
        store.openAudioStream = { f, _ -> DiaryFailingAfterWrites(f, failOnCall = 4) }
        val encoder = CountingCloseEncoder()
        val audio = SelfFlushingAudioSource(sine(5 * sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        val rec = DiaryRecording(store, audio, { encoder }, { "Africa/Cairo" }, flushMs = 2000, now = { now })

        rec.start() // runs the whole recording (including the failing flush) synchronously

        val state = rec.state.value
        assertTrue(state is RecState.Failed)
        assertEquals("Storage is full: the recording was saved up to here", (state as RecState.Failed).message)
        assertFalse(audio.running)
        assertEquals(1, encoder.closeCalls)

        rec.stop() // already failed: a no-op, must not close the encoder again
        assertEquals(1, encoder.closeCalls)
    }

    @Test
    fun encoder_exception_fails_cleanly() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { ThrowingEncoder() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate) // encode() throws on the first chunk

        val state = rec.state.value
        assertTrue(state is RecState.Failed)
        assertEquals("Recording stopped: the audio encoder failed", (state as RecState.Failed).message)
        assertFalse(audio.running)
    }

    @Test
    fun update_last_reseals_the_just_finished_entry() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()
        val id = (rec.state.value as RecState.Saved).entryId

        assertTrue(rec.updateLast { it.copy(mood = Mood(scale = 5)) })

        val listed = store.list(device.private)
        assertEquals(5, listed[0].entry!!.mood?.scale)

        // A new start() drops the handle: updateLast after it must not touch the old entry.
        rec.start()
        assertFalse(rec.updateLast { it.copy(mood = Mood(scale = 1)) }) // nothing applied: the caller says so
        val stillFive = store.list(device.private).first { it.id == id }
        assertEquals(5, stillFive.entry!!.mood?.scale)
    }

    @Test
    fun no_recipients_fails_with_its_message() {
        // Neither a device key nor a recovery key: EntryStore.create's writeMeta throws
        // NoRecipients, not an IOException - start() must still report Failed with its message
        // rather than let it escape.
        val store = EntryStore(tmp.root, { throw NoRecipients() }, { now }, resumeKeys = InMemoryResumeKeys())
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()

        val state = rec.state.value
        assertTrue(state is RecState.Failed)
        val failed = state as RecState.Failed
        assertEquals(null, failed.entryId)
        assertEquals("Set a screen lock or add a recovery key before recording.", failed.message)
        assertFalse(audio.running)
    }

    @Test
    fun close_throwing_still_fails_cleanly() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { CloseThrowingEncoder() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        // encode() throws -> fail() -> closing the encoder also throws: must not escape write()
        // (it would otherwise propagate up through the recorder thread's own call stack), and
        // Failed must still be reported.
        audio.push(samples, chunk = 1600, flushEvery = 2 * sampleRate)

        val state = rec.state.value
        assertTrue(state is RecState.Failed)
        assertEquals("Recording stopped: the audio encoder failed", (state as RecState.Failed).message)
    }

    @Test
    fun update_last_reports_nothing_applied() {
        // A fresh DiaryRecording (the process died between Stop and the mood tap): there is no
        // last entry to reseal - updateLast must say so, not silently report success.
        val rec = DiaryRecording(newStore(), FakeAudioSource(), { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        assertFalse(rec.updateLast { it.copy(mood = Mood(scale = 3)) })
    }

    @Test
    fun stop_while_mic_opening_stops_after_start() {
        val store = newStore()
        val audio = SlowOpeningAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        val starter = Thread { rec.start() }.apply { start() }
        assertTrue(audio.entered.await(5, TimeUnit.SECONDS))
        // The microphone is still opening: not Recording yet, so the Stop below is queued
        // (pendingStop) rather than run against a microphone that isn't open.
        assertFalse(rec.state.value is RecState.Recording)
        rec.stop()
        audio.release.countDown()
        starter.join(5000)

        assertTrue(rec.state.value is RecState.Saved)
        assertFalse(audio.running) // the microphone was stopped once it had actually opened
        assertEquals(1, store.list(device.private).size)
    }

    @Test
    fun double_stop_runs_once() {
        val store = newStore()
        val audio = ReentrantStopAudioSource()
        val encoder = CountingCloseEncoder()
        val rec = DiaryRecording(store, audio, { encoder }, { "Africa/Cairo" }, now = { now })

        rec.start()
        // A second Stop (notification and screen button both tapped) lands while the first is
        // still stopping the microphone.
        audio.onStop = { rec.stop() }
        rec.stop()

        assertTrue(rec.state.value is RecState.Saved)
        assertEquals(1, audio.stopCalls)
        assertEquals(1, encoder.drainCalls)
        assertEquals(1, encoder.closeCalls)
        assertEquals(1, store.list(device.private).size)
    }

    @Test
    fun mark_appends_the_audio_offset() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        // Nothing recording yet: no mark.
        assertEquals(null, rec.mark())
        rec.start()
        audio.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate) // 1 s
        assertEquals(1000L, rec.mark())
        audio.push(sine(sampleRate / 2), chunk = 1600, flushEvery = 2 * sampleRate) // 1.5 s
        assertEquals(1500L, rec.mark())
        rec.stop()
        assertEquals(null, rec.mark())

        val entry = store.list(device.private).single().entry!!
        assertEquals(listOf(1000L, 1500L), entry.marks)
        assertEquals(State.Done, entry.state)
    }

    @Test
    fun discard_last_deletes_a_short_recording() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        audio.push(sine(sampleRate * 3), chunk = 1600, flushEvery = 2 * sampleRate) // 3 s
        rec.stop()

        // Already uploaded: kept.
        assertFalse(rec.discardLast { true })
        assertEquals(1, store.list(device.private).size)
        assertTrue(rec.discardLast { false })
        assertEquals(0, store.list(device.private).size)
        // Nothing left to discard.
        assertFalse(rec.discardLast { false })
    }

    @Test
    fun discard_last_keeps_a_long_recording() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        audio.push(sine(sampleRate * 6), chunk = 1600, flushEvery = 2 * sampleRate) // 6 s
        rec.stop()

        assertFalse(rec.discardLast { false })
        assertEquals(1, store.list(device.private).size)
    }

    // --- Pause and resume (spec §3 goals 1-3) ---

    private fun store(keys: ResumeKeys) = EntryStore(tmp.root, { listOf(Recipient("device:diary-device-v1", device.public)) }, { now }, resumeKeys = keys)

    private fun concat(frames: List<ByteArray>) = ByteArrayOutputStream().apply { frames.forEach { write(it) } }.toByteArray()

    @Test
    fun a_paused_review_telling_resumes_about_the_week() {
        val keys = InMemoryResumeKeys()
        val store = store(keys)
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        val week = About.Range("2026-12-21", "2026-12-27")

        assertTrue(rec.begin(RecTarget.Review(week)))
        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        assertTrue(rec.pause(PauseReason.User))
        assertEquals(week, store.list(device.private).single().entry!!.about)

        // After a kill: a fresh recording finds it paused and resumes it, still about the week.
        val audio2 = FakeAudioSource()
        val rec2 = DiaryRecording(store(keys), audio2, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        assertEquals(id, rec2.recoverPaused())
        assertTrue(rec2.resume(id, device.private))
        audio2.push(sine(2 * sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        rec2.stop()

        val entry = store(keys).openForRead(id, device.private).entry
        assertEquals(State.Done, entry.state)
        assertEquals(Kind.spoken, entry.kind)
        assertEquals(week, entry.about)
        assertEquals(3000L, entry.durationMs)
    }

    @Test
    fun pause_then_resume_continues_same_entry() {
        val keys = InMemoryResumeKeys()
        val store = store(keys)
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        val first = sine(sampleRate) // 1 s, never flushed by the source: pause must seal it
        audio.push(first, chunk = 1600, flushEvery = 2 * sampleRate)
        assertTrue(rec.pause(PauseReason.User))

        assertEquals(RecState.Paused(id, 1000), rec.state.value)
        assertEquals(id, rec.pausedId)
        assertEquals(PauseReason.User, rec.pauseReason)
        assertFalse(audio.running)
        assertEquals(null, store.activeId)
        assertTrue(keys.has(id))
        assertEquals(State.Paused, store.list(device.private).single().entry!!.state)

        assertTrue(rec.resume(id))
        val resumed = rec.state.value as RecState.Recording
        assertEquals(id, resumed.entryId)
        assertEquals(now - 1000, resumed.startedAt) // the clock goes on from 1:00... 0:01
        assertTrue(audio.running)
        val second = sine(2 * sampleRate)
        audio.push(second, chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()

        assertEquals(RecState.Saved(id, 3000), rec.state.value)
        val entry = store.list(device.private).single().entry!!
        assertEquals(id, entry.id)
        assertEquals(State.Done, entry.state)
        assertEquals(3000L, entry.durationMs)
        assertEquals(listOf(1000L), entry.pauses)
        assertArrayEquals(toBytes(first) + toBytes(second), concat(framesOf(store, id)))
        assertFalse(keys.has(id))
    }

    @Test
    fun stop_from_paused_finishes() {
        val keys = InMemoryResumeKeys()
        val store = store(keys)
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        assertTrue(rec.pause(PauseReason.User))
        rec.stop()

        assertEquals(RecState.Saved(id, 1000), rec.state.value)
        assertEquals(null, rec.pausedId)
        val entry = store.list(device.private).single().entry!!
        assertEquals(State.Done, entry.state)
        assertEquals(1000L, entry.durationMs)
        assertEquals(listOf(1000L), entry.pauses)
        assertFalse(keys.has(id))
        // The wrap-up can still write to it, public keys only.
        assertTrue(rec.updateLast { it.copy(marks = listOf(500L)) })
        assertEquals(listOf(500L), store.list(device.private).single().entry!!.marks)
    }

    @Test
    fun cancel_from_paused_discards() {
        val keys = InMemoryResumeKeys()
        val store = store(keys)
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        assertTrue(rec.pause(PauseReason.User))
        rec.cancel()

        assertEquals(RecState.Discarded(id), rec.state.value)
        assertTrue(store.list(device.private).isEmpty())
        assertFalse(keys.has(id))
    }

    @Test
    fun begin_refused_while_paused() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        assertTrue(rec.pause(PauseReason.User))

        assertFalse(rec.begin())
        rec.start() // ignored too: one paused entry at a time
        assertEquals(RecState.Paused(id, 1000), rec.state.value)
        assertEquals(id, rec.pausedId)
        assertEquals(1, store.list(device.private).size)
    }

    @Test
    fun mic_lost_pauses_instead_of_failing() {
        val keys = InMemoryResumeKeys()
        val store = store(keys)
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now }, offThread = { it() })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        audio.onLost!!.invoke() // another app took the microphone
        audio.onLost!!.invoke() // a second signal for the same loss changes nothing

        assertEquals(RecState.Paused(id, 1000), rec.state.value)
        assertEquals(PauseReason.MicTaken, rec.pauseReason)
        assertFalse(audio.running)
        assertTrue(keys.has(id))
    }

    @Test
    fun mic_lost_before_any_audio_stops_instead_of_hanging() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now }, offThread = { it() })

        rec.start()
        audio.onLost!!.invoke()

        assertFalse(rec.state.value is RecState.Recording)
        assertFalse(audio.running)
    }

    @Test
    fun pause_with_nothing_recorded_is_refused() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        assertFalse(rec.pause(PauseReason.User)) // nothing recording at all
        rec.start()
        assertFalse(rec.pause(PauseReason.User)) // no audio yet: nothing to resume into
        assertTrue(rec.state.value is RecState.Recording)
        assertTrue(audio.running)
    }

    @Test
    fun crashed_entry_becomes_paused_on_start() {
        val keys = InMemoryResumeKeys() // survives the "kill", as the key file does
        val before = store(keys)
        val audio1 = FakeAudioSource()
        val rec1 = DiaryRecording(before, audio1, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        rec1.start()
        val id = (rec1.state.value as RecState.Recording).entryId
        val sealed = sine(3 * sampleRate)
        audio1.push(sealed, chunk = 1600, flushEvery = 2 * sampleRate) // 2 s sealed, the last 1 s lost
        // Killed here: nothing more of rec1 runs.

        val after = store(keys)
        val audio2 = FakeAudioSource()
        val rec2 = DiaryRecording(after, audio2, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        assertEquals(id, rec2.recoverPaused())
        assertEquals(RecState.Paused(id, 0), rec2.state.value) // length unknown until unlocked
        assertEquals(id, rec2.pausedId)
        assertEquals(PauseReason.Crash, rec2.pauseReason)
        assertTrue(rec2.pausedNeedsKey())
        assertFalse(rec2.begin())

        assertFalse(rec2.resume(id)) // after a kill the meta needs the private key
        assertEquals(RecState.Paused(id, 0), rec2.state.value)

        assertTrue(rec2.resume(id, device.private))
        assertEquals(now - 2000, (rec2.state.value as RecState.Recording).startedAt)
        val more = sine(sampleRate)
        audio2.push(more, chunk = 1600, flushEvery = 2 * sampleRate)
        rec2.stop()

        assertEquals(RecState.Saved(id, 3000), rec2.state.value)
        val entry = after.list(device.private).single().entry!!
        assertEquals(State.Done, entry.state)
        assertEquals(listOf(2000L), entry.pauses) // the crash is where it paused
        assertArrayEquals(toBytes(sealed.copyOfRange(0, 2 * sampleRate)) + toBytes(more), concat(framesOf(after, id)))
    }

    @Test
    fun crashed_entry_can_be_stopped_with_a_corrupt_resume_key() {
        val keys = InMemoryResumeKeys()
        val before = store(keys)
        val audio1 = FakeAudioSource()
        val rec1 = DiaryRecording(before, audio1, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        rec1.start()
        val id = (rec1.state.value as RecState.Recording).entryId
        audio1.push(sine(3 * sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)

        // The key file is there (has) but won't unwrap (load), as FileResumeKeys reports a corrupt one.
        val corrupt = object : ResumeKeys by keys {
            override fun load(entryId: String): Pair<ByteArray, ByteArray>? = null
            override fun has(entryId: String) = keys.has(entryId)
        }
        val after = store(corrupt)
        val rec2 = DiaryRecording(after, FakeAudioSource(), { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        assertEquals(id, rec2.recoverPaused())
        assertFalse(rec2.resume(id, device.private))
        assertTrue(rec2.state.value is RecState.Paused)

        rec2.stop(device.private)
        assertEquals(RecState.Saved(id, 2000), rec2.state.value)
        val entry = after.list(device.private).single().entry!!
        assertEquals(State.Done, entry.state)
        assertEquals(2000L, entry.durationMs)
        assertFalse(keys.has(id))
    }

    @Test
    fun crashed_entry_can_be_cancelled_without_a_key() {
        val keys = InMemoryResumeKeys()
        val before = store(keys)
        val audio1 = FakeAudioSource()
        val rec1 = DiaryRecording(before, audio1, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        rec1.start()
        val id = (rec1.state.value as RecState.Recording).entryId
        audio1.push(sine(3 * sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)

        val after = store(keys)
        val rec2 = DiaryRecording(after, FakeAudioSource(), { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        assertEquals(id, rec2.recoverPaused())
        rec2.cancel()
        assertEquals(RecState.Discarded(id), rec2.state.value)
        assertTrue(after.list(device.private).isEmpty())
        assertFalse(keys.has(id))
    }

    @Test
    fun pause_resume_pause_resume_never_reuses_an_index() {
        val store = newStore()
        val seen = mutableListOf<Long>()
        store.onAudioEncrypt = { seen += it }
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        val parts = List(3) { sine(sampleRate) }
        audio.push(parts[0], chunk = 1600, flushEvery = 2 * sampleRate)
        assertTrue(rec.pause(PauseReason.User))
        assertTrue(rec.resume(id))
        audio.push(parts[1], chunk = 1600, flushEvery = 2 * sampleRate)
        assertTrue(rec.pause(PauseReason.MicTaken))
        assertEquals(PauseReason.MicTaken, rec.pauseReason)
        assertTrue(rec.resume(id))
        audio.push(parts[2], chunk = 1600, flushEvery = 2 * sampleRate)
        rec.stop()

        assertEquals(seen.distinct(), seen)
        val entry = store.list(device.private).single().entry!!
        assertEquals(listOf(1000L, 2000L), entry.pauses)
        assertEquals(3000L, entry.durationMs)
        assertArrayEquals(parts.map(::toBytes).reduce { a, b -> a + b }, concat(framesOf(store, id)))
    }

    @Test
    fun audio_duration_reads_opus_tocs_and_pcm_sizes() {
        // Two CELT 20 ms packets (TOC config 19, one frame each), u16 BE length-prefixed, then a torn prefix.
        val packet = byteArrayOf((19 shl 3).toByte(), 1, 2, 3)
        val frame = ByteArrayOutputStream().apply {
            repeat(2) {
                write(0)
                write(packet.size)
                write(packet)
            }
            write(0)
            write(9) // says 9 bytes, has none: ignored
        }.toByteArray()
        assertEquals(80L, audioDurationMs(Codec.opus, sequenceOf(frame, frame)))
        assertEquals(1500L, audioDurationMs(Codec.pcm_s16le, sequenceOf(ByteArray(32_000), ByteArray(16_000))))
    }

    // A kill mid-recording, then an edit through ReadEntry (the Entry screen) before the
    // resume or stop: the cut must still be measured from the audio, not taken from meta.
    private fun killedThenEdited(keys: InMemoryResumeKeys): Pair<EntryStore, String> {
        val before = store(keys)
        val audio1 = FakeAudioSource()
        val rec1 = DiaryRecording(before, audio1, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        rec1.start()
        val id = (rec1.state.value as RecState.Recording).entryId
        audio1.push(sine(3 * sampleRate), chunk = 1600, flushEvery = 2 * sampleRate) // 2 s sealed
        // Killed here.
        val after = store(keys)
        after.openForRead(id, device.private).update { it.copy(hidden = true) }
        return after to id
    }

    @Test
    fun crashed_entry_edited_then_resumed_measures_its_audio() {
        val (after, id) = killedThenEdited(InMemoryResumeKeys())
        val audio2 = FakeAudioSource()
        val rec2 = DiaryRecording(after, audio2, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        assertEquals(id, rec2.recoverPaused())
        assertFalse("measuring the cut needs the key", rec2.resume(id))
        assertTrue(rec2.resume(id, device.private))
        assertEquals(now - 2000, (rec2.state.value as RecState.Recording).startedAt)
        audio2.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        rec2.stop()

        assertEquals(RecState.Saved(id, 3000), rec2.state.value)
        val entry = after.list(device.private).single().entry!!
        assertEquals(3000L, entry.durationMs)
        assertEquals(listOf(2000L), entry.pauses)
        assertTrue(entry.hidden)
    }

    @Test
    fun crashed_entry_edited_then_stopped_measures_its_audio() {
        val (after, id) = killedThenEdited(InMemoryResumeKeys())
        val rec2 = DiaryRecording(after, FakeAudioSource(), { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        assertEquals(id, rec2.recoverPaused())
        rec2.stop() // no key: can't measure, stays paused
        assertEquals(RecState.Paused(id, 0), rec2.state.value)
        rec2.stop(device.private)

        assertEquals(RecState.Saved(id, 2000), rec2.state.value)
        assertEquals(2000L, after.list(device.private).single().entry!!.durationMs)
    }

    @Test
    fun a_stale_mic_lost_signal_leaves_the_next_session_alone() {
        val store = newStore()
        val audio = FakeAudioSource()
        val queued = mutableListOf<() -> Unit>()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now }, offThread = { queued += it })

        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        audio.onLost!!.invoke() // the "mic-lost" thread starts, but doesn't get to run yet
        assertTrue(rec.pause(PauseReason.User))
        assertTrue(rec.resume(id))
        queued.forEach { it() } // ...and runs now, against the resumed session

        assertTrue(rec.state.value is RecState.Recording)
        assertTrue(audio.running)

        // A loss in the new session still pauses it.
        audio.onLost!!.invoke()
        queued.last()()
        assertEquals(PauseReason.MicTaken, rec.pauseReason)
        assertTrue(rec.state.value is RecState.Paused)
    }

    @Test
    fun deleting_the_paused_entry_clears_paused() {
        val store = store(InMemoryResumeKeys())
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        assertTrue(rec.pause(PauseReason.User))

        // Sync's purge (Delete everywhere) goes through the same store.
        assertTrue(store.discard(id))
        assertEquals(RecState.Idle, rec.state.value)
        assertEquals(null, rec.pausedId)
        assertEquals(null, rec.pauseReason)
        assertTrue(rec.begin())
    }

    @Test
    fun a_paused_entry_whose_directory_is_gone_clears_paused() {
        val store = store(InMemoryResumeKeys())
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        assertTrue(rec.pause(PauseReason.User))

        assertTrue(File(tmp.root, id).deleteRecursively()) // gone some other way
        assertFalse(rec.resume(id))
        assertEquals(RecState.Idle, rec.state.value)
        assertFalse(audio.running)
    }

    private fun pausedWithHook(store: EntryStore, audio: HookAudioSource): Pair<DiaryRecording, String> {
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(sine(sampleRate))
        return rec to id
    }

    @Test
    fun a_stop_during_a_pause_is_queued_and_saves() {
        val keys = InMemoryResumeKeys()
        val store = store(keys)
        val audio = HookAudioSource()
        val (rec, id) = pausedWithHook(store, audio)
        audio.onStop = { rec.stop() } // the notification's Stop while the pause drains
        assertTrue(rec.pause(PauseReason.User))
        assertEquals(RecState.Saved(id, 1000), rec.state.value)
        assertFalse(keys.has(id))
    }

    @Test
    fun a_cancel_during_a_pause_is_queued_and_discards() {
        val keys = InMemoryResumeKeys()
        val store = store(keys)
        val audio = HookAudioSource()
        val (rec, id) = pausedWithHook(store, audio)
        audio.onStop = { rec.cancel() }
        assertTrue(rec.pause(PauseReason.User))
        assertEquals(RecState.Discarded(id), rec.state.value)
        assertTrue(store.list(device.private).isEmpty())
    }

    @Test
    fun a_stop_during_a_resume_is_queued_and_saves() {
        val keys = InMemoryResumeKeys()
        val store = store(keys)
        val audio = HookAudioSource()
        val (rec, id) = pausedWithHook(store, audio)
        assertTrue(rec.pause(PauseReason.User))
        audio.onStart = { rec.stop() } // Stop while the microphone reopens
        assertTrue(rec.resume(id))
        assertEquals(RecState.Saved(id, 1000), rec.state.value)
        assertFalse(audio.running)
    }

    @Test
    fun a_cancel_during_a_resume_is_queued_and_discards() {
        val keys = InMemoryResumeKeys()
        val store = store(keys)
        val audio = HookAudioSource()
        val (rec, id) = pausedWithHook(store, audio)
        assertTrue(rec.pause(PauseReason.User))
        audio.onStart = { rec.cancel() }
        assertTrue(rec.resume(id))
        assertEquals(RecState.Discarded(id), rec.state.value)
        assertTrue(store.list(device.private).isEmpty())
    }

    @Test
    fun a_pause_here_knows_when_it_paused() {
        val store = newStore()
        val audio = FakeAudioSource()
        val rec = DiaryRecording(store, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        assertNull(rec.pausedAt)
        rec.start()
        val id = (rec.state.value as RecState.Recording).entryId
        audio.push(sine(sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        assertTrue(rec.pause(PauseReason.User))
        assertEquals(now, rec.pausedAt)
        assertTrue(rec.resume(id))
        assertNull(rec.pausedAt)
    }

    @Test
    fun a_paused_entry_found_at_start_has_no_pause_time() {
        // After a kill the moment it stopped isn't known (and its meta is sealed): none.
        val keys = InMemoryResumeKeys()
        val storeA = store(keys)
        val audio = FakeAudioSource()
        val recA = DiaryRecording(storeA, audio, { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        recA.start()
        audio.push(sine(2 * sampleRate), chunk = 1600, flushEvery = 2 * sampleRate)
        val recB = DiaryRecording(store(keys), FakeAudioSource(), { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        recB.recoverPaused()
        assertNull(recB.pausedAt)
    }

    @Test
    fun a_stop_from_paused_that_fails_is_reported() {
        // A key-needed entry stopped without the key (a queued Stop after a failed resume does
        // exactly this): still paused, and onRefused says so (the UI's Refused banner).
        val (after, id) = killedThenEdited(InMemoryResumeKeys())
        val rec2 = DiaryRecording(after, FakeAudioSource(), { PcmPassthrough() }, { "Africa/Cairo" }, now = { now })
        var refused = 0
        rec2.onRefused = { refused++ }
        rec2.recoverPaused()
        assertFalse(rec2.resume(id)) // no key: refused, nothing queued
        rec2.stop()
        assertEquals(RecState.Paused(id, 0), rec2.state.value)
        assertEquals(1, refused)
        rec2.stop(device.private)
        assertEquals(RecState.Saved(id, 2000), rec2.state.value)
        assertEquals(1, refused)
    }
}
