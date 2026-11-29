package nixconf.grove

import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.PlaybackParams
import java.nio.ByteBuffer
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Opus always decodes at 48 kHz regardless of the input rate recorded in OpusHead (RFC 7845);
// pcm_s16le was recorded (and must be played back) at the encoder's own rate.
private const val OPUS_SAMPLE_RATE = 48000
private const val PCM_SAMPLE_RATE = 16000
private const val PCM_PIECE_BYTES = 640 // 20 ms of 16 kHz mono PCM16
private const val REPORT_MS = 50L // how often positionMs moves while playing
private const val SEEK_PREROLL_NS = 80_000_000L
private const val OPUS_MIME = "audio/opus"
private const val TIMEOUT_US = 10_000L
private const val NO_PROGRESS_NS = 1_000_000_000L // ~1 s of no progress before giving up
private const val TAIL_DRAIN_TIMEOUT_NS = 2_000_000_000L // bounded wait for AudioTrack to finish playing out what's queued

/**
 * The three CSD buffers a `MediaCodec.createDecoderByType("audio/opus")` decoder needs,
 * derived from [opusHead] (the raw OpusHead [Entry.codecConfig] carries, per R17): csd-0 is
 * the OpusHead itself; csd-1 is the pre-skip (OpusHead bytes 10..11, little-endian) converted
 * from samples at 48 kHz to nanoseconds, as an 8-byte little-endian long; csd-2 is a fixed
 * 80ms seek-preroll, same encoding. Pure (no MediaCodec/Android dependency) so it is
 * JVM-testable even though the decoder itself is not.
 */
fun opusDecoderCsd(opusHead: ByteArray): Triple<ByteArray, ByteArray, ByteArray> {
    val preSkip = (opusHead[10].toInt() and 0xFF) or ((opusHead[11].toInt() and 0xFF) shl 8)
    val preSkipNs = preSkip.toLong() * 1_000_000_000L / OPUS_SAMPLE_RATE
    return Triple(opusHead, longToLe8(preSkipNs), longToLe8(SEEK_PREROLL_NS))
}

private fun longToLe8(v: Long): ByteArray {
    val out = ByteArray(8)
    var x = v
    for (i in 0 until 8) {
        out[i] = (x and 0xFF).toByte()
        x = x ushr 8
    }
    return out
}

/** Channel count out of an OpusHead (byte 9); defaults to mono if the header is too short to say. */
private fun channelCountOf(opusHead: ByteArray): Int = if (opusHead.size > 9) (opusHead[9].toInt() and 0xFF).coerceAtLeast(1) else 1

/**
 * Plays one entry's audio: Opus via `MediaCodec.createDecoderByType("audio/opus")` (CSD from
 * [opusDecoderCsd]), PCM straight into [AudioTrack]. Decoding runs on its own thread, started
 * by [play] and parked by [pause]. Decoded PCM never touches disk (constraints.md): it goes
 * straight from the decoder's output buffer into [AudioTrack].
 *
 * Audio frame plaintext: Opus frames are repeated `u16 BE len | packet`
 * (DiaryRecording.appendToBuffer) - one frame may hold several packets, but one *packet* is
 * always exactly one MediaCodec input buffer. A packet's length comes from its own TOC byte
 * ([OpusToc]), not an assumed 20 ms. PCM frames are raw PCM16LE, written in 20 ms pieces.
 *
 * Each run ("pass") opens the audio, a fresh decoder and a fresh track, and starts at a
 * position: [seekTo] (and [skip], ±10 s) ends the current pass and starts the next one at the
 * nearest packet, decoding [Seek.PREROLL_US] before it silently ([Seek.phase]); paused, the
 * new pass waits at its first packet. Frames are decrypted from the start each pass - cheap
 * next to decoding, and the file has no index to jump with.
 *
 * [positionMs] is what is being heard: the pass's start plus the track's playback head
 * ([Seek.positionMs]), so it follows [speed] and doesn't run ahead by the track's buffer.
 * [playing] follows what the player is actually doing: true once [play] has a decode thread
 * running, false on [pause], on reaching the end (where [positionMs] goes back to 0 - a later
 * [play] starts over), or on any failure (never crashes the process).
 */
class OpusPlayer(private val entry: EntryStore.ReadEntry) {
    private val mutablePositionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = mutablePositionMs.asStateFlow()

    private val mutablePlaying = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = mutablePlaying.asStateFlow()

    private val mutableSpeed = MutableStateFlow(1f)

    /** Playback speed ([Speed.STEPS]); pitch stays. */
    val speed: StateFlow<Float> = mutableSpeed.asStateFlow()

    /**
     * Set when the decode thread dies (e.g. [EntryStore.ReadEntry.useAudioFrames] unwrapping
     * the entry key past the Keystore's 300s auth window: `useAudioFrames` is only ever called
     * lazily, at [play] time, not when this player is constructed - so a `Play` tapped long
     * after unlock can still need a fresh one). Null on a fresh [play] attempt - the caller
     * (EntryScreen) maps [needsUnlock] on this to asking for unlock, anything else to a short
     * failure message.
     */
    private val mutableError = MutableStateFlow<Throwable?>(null)
    val error: StateFlow<Throwable?> = mutableError.asStateFlow()

    /** The entry's own recorded duration (Task 3/7); 0 for one never finished. */
    val durationMs: Long = entry.entry.durationMs

    private val lock = Object()

    @Volatile private var wantsPlaying = false

    @Volatile private var released = false

    // A seek for the running pass to pick up (guarded by lock).
    private var pendingSeekMs: Long? = null

    // Where the next decode thread starts (guarded by lock): a seek while stopped.
    private var startAtMs = 0L
    private var thread: Thread? = null

    fun play() {
        synchronized(lock) {
            if (released) return
            wantsPlaying = true
            mutablePlaying.value = true
            if (thread == null) {
                mutableError.value = null // a fresh attempt - e.g. after onRequestUnlock() succeeded - starts clean
                val from = startAtMs
                thread = Thread({ runLoop(from) }, "diary-opus-player").apply { isDaemon = true; start() }
            } else {
                lock.notifyAll()
            }
        }
    }

    fun pause() {
        synchronized(lock) {
            wantsPlaying = false
            mutablePlaying.value = false
        }
    }

    /** Plays (or, paused, waits) from [ms], clamped to the recording. */
    fun seekTo(ms: Long) {
        synchronized(lock) {
            if (released) return
            val target = Seek.clamp(ms, durationMs)
            mutablePositionMs.value = target
            if (thread == null) {
                startAtMs = target
            } else {
                pendingSeekMs = target
                lock.notifyAll()
            }
        }
    }

    /** −10 s / +10 s: [deltaMs] from where the player is now. */
    fun skip(deltaMs: Long) {
        val from = synchronized(lock) { pendingSeekMs ?: mutablePositionMs.value }
        seekTo(Seek.skip(from, deltaMs, durationMs))
    }

    /** The next speed step; applied to the track within a packet. */
    fun nextSpeed() {
        mutableSpeed.value = Speed.next(mutableSpeed.value)
    }

    /**
     * Stops the decode thread and releases the file/track. Idempotent. Only *signals* the
     * thread to stop and returns immediately - never joins it, so this is safe to call from
     * the main thread (e.g. a DisposableEffect's onDispose): the thread releases its own
     * AudioTrack/MediaCodec/file handle as it exits on its own.
     */
    fun release() {
        synchronized(lock) {
            released = true
            wantsPlaying = false
            mutablePlaying.value = false
            lock.notifyAll()
        }
    }

    /** How one pass ended. */
    private sealed interface PassEnd {
        data object End : PassEnd
        data object Released : PassEnd
        data class SeekTo(val ms: Long) : PassEnd
    }

    // Runs on its own thread: one pass after another until the end, a release or a failure.
    // Every failure is caught here - AudioTrack/MediaCodec construction included - so a
    // playback problem ends playback cleanly (playing -> false) instead of ever taking the
    // process down with an uncaught exception on this thread.
    private fun runLoop(fromMs: Long) {
        var ended = false
        try {
            var start = fromMs
            while (true) {
                when (val end = playPass(start)) {
                    is PassEnd.SeekTo -> start = end.ms
                    PassEnd.End -> {
                        ended = true
                        break
                    }
                    PassEnd.Released -> break
                }
            }
        } catch (e: Exception) {
            DiaryLog.w("entry ${entry.entry.id}: playback stopped (${e.javaClass.simpleName})")
            mutableError.value = e
        } finally {
            synchronized(lock) {
                thread = null
                wantsPlaying = false
                mutablePlaying.value = false
                // A seek that came in as this thread was finishing still counts; else the end
                // starts over, and a failure resumes where it was.
                val seek = pendingSeekMs
                pendingSeekMs = null
                startAtMs = when {
                    seek != null -> seek
                    ended -> 0L
                    else -> mutablePositionMs.value
                }
                mutablePositionMs.value = startAtMs
            }
        }
    }

    private fun playPass(startMs: Long): PassEnd {
        val codec = entry.entry.codec
        val opusHead = if (codec == Codec.opus) Base64.getDecoder().decode(entry.entry.codecConfig.orEmpty()) else null
        if (opusHead != null) {
            // Our own encoder only ever produces mono (OpusEncoder.kt); anything else is a
            // format this player doesn't know how to map to an AudioTrack channel mask - fail
            // cleanly rather than guess.
            check(channelCountOf(opusHead) == 1) { "OpusPlayer supports mono only (got ${channelCountOf(opusHead)} channels)" }
        }
        val rate = if (codec == Codec.opus) OPUS_SAMPLE_RATE else PCM_SAMPLE_RATE
        val track = makeAudioTrack(rate)
        var end: PassEnd = PassEnd.End
        try {
            val clock = PassClock(track, startMs, rate)
            entry.useAudioFrames { frames ->
                val decoder = opusHead?.let(::makeOpusDecoder)
                try {
                    end = if (decoder != null) playOpus(frames, decoder, clock) else playPcm(frames, clock)
                } finally {
                    decoder?.let { stopQuietly(it) }
                }
            }
            // AudioTrack.write() only queues data - stopping right away would cut off what's
            // still buffered in the track, dropping the last ~1s. Wait (bounded) for it.
            if (end == PassEnd.End) end = drainAudioTrackTail(clock)
        } finally {
            // A seek or release silences at once (pause + flush); the natural end has played out.
            // stop() and release() each in their own try: if makeAudioTrack()/track.play()
            // never got the track into STATE_INITIALIZED, stop() throws - and without its own
            // try, that would skip release() and leak the native track.
            try {
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    if (end != PassEnd.End) {
                        track.pause()
                        track.flush()
                    }
                    track.stop()
                }
            } catch (e: Exception) {
                DiaryLog.w("entry ${entry.entry.id}: AudioTrack.stop() failed (${e.javaClass.simpleName})")
            }
            try {
                track.release()
            } catch (e: Exception) {
                DiaryLog.w("entry ${entry.entry.id}: AudioTrack.release() failed (${e.javaClass.simpleName})")
            }
        }
        return end
    }

    private fun playOpus(frames: Sequence<ByteArray>, decoder: MediaCodec, clock: PassClock): PassEnd {
        val targetUs = clock.startMs * 1000
        var packetStartUs = 0L
        for (frame in frames) {
            for (packet in splitOpusPackets(frame)) {
                val endUs = packetStartUs + OpusToc.durationUs(packet)
                val phase = Seek.phase(endUs, targetUs)
                if (phase != Seek.Phase.Skip) {
                    checkpoint(clock)?.let { return it }
                    feedOpusPacket(decoder, packet, packetStartUs)
                    clock.written += drainOpusOutput(decoder, clock.track.takeIf { phase == Seek.Phase.Play }, waitForOne = true)
                    clock.report()
                }
                packetStartUs = endUs
            }
        }
        return PassEnd.End
    }

    private fun playPcm(frames: Sequence<ByteArray>, clock: PassClock): PassEnd {
        val targetByte = Seek.pcmByte(clock.startMs)
        var frameStart = 0L
        for (frame in frames) {
            val from = Seek.pcmFrom(frameStart, frame.size, targetByte)
            frameStart += frame.size
            if (from == null) continue
            // 20 ms pieces, so a pause or seek is picked up within one.
            var offset = from
            while (offset < frame.size) {
                checkpoint(clock)?.let { return it }
                val n = minOf(PCM_PIECE_BYTES, frame.size - offset)
                clock.track.write(frame, offset, n)
                clock.written += n / 2 // 16-bit mono: 2 bytes/frame
                offset += n
                clock.report()
            }
        }
        return PassEnd.End
    }

    // Before each packet: blocks while paused (pausing the track too, so it doesn't just run
    // on until its buffer underruns), and returns how the pass ends when released or a seek
    // came in; null to carry on (playing, at the current speed).
    private fun checkpoint(clock: PassClock): PassEnd? {
        synchronized(lock) {
            val track = clock.track
            if (!wantsPlaying && !released && pendingSeekMs == null && track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
            while (!wantsPlaying && !released && pendingSeekMs == null) lock.wait()
            if (released) return PassEnd.Released
            pendingSeekMs?.let {
                pendingSeekMs = null
                return PassEnd.SeekTo(it)
            }
            clock.applySpeed(mutableSpeed.value)
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
            return null
        }
    }

    // Bounded wait for the track's playback head to reach what was actually written, so the
    // stop() after it doesn't cut off buffered-but-not-yet-played audio. A release or seek
    // ends it at once; a pause pauses the track and waits like any other point.
    private fun drainAudioTrackTail(clock: PassClock): PassEnd {
        var deadline = System.nanoTime() + TAIL_DRAIN_TIMEOUT_NS
        while (clock.played() < clock.written && System.nanoTime() < deadline) {
            val paused = !wantsPlaying
            checkpoint(clock)?.let { return it }
            if (paused) deadline = System.nanoTime() + TAIL_DRAIN_TIMEOUT_NS
            clock.report()
            Thread.sleep(20)
        }
        return PassEnd.End
    }

    /** One pass's track and what it has been given and has played. */
    private inner class PassClock(val track: AudioTrack, val startMs: Long, private val rate: Int) {
        var written = 0L
        private var appliedSpeed = 1f
        private var reported = -1L

        fun played(): Long = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL

        // Throttled: a new value only every REPORT_MS of audio, and never over a pending seek.
        fun report() {
            val now = Seek.positionMs(startMs, played(), rate)
            if (reported >= 0 && now - reported < REPORT_MS) return
            synchronized(lock) { if (pendingSeekMs == null) mutablePositionMs.value = now }
            reported = now
        }

        fun applySpeed(speed: Float) {
            if (speed == appliedSpeed) return
            appliedSpeed = speed
            try {
                track.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f)
            } catch (e: Exception) {
                // Some outputs refuse a speed (offloaded, or out of range): play on at 1x.
                DiaryLog.w("entry ${entry.entry.id}: speed $speed refused (${e.javaClass.simpleName})")
            }
        }
    }

    private fun makeOpusDecoder(opusHead: ByteArray): MediaCodec {
        val channels = channelCountOf(opusHead)
        val (csd0, csd1, csd2) = opusDecoderCsd(opusHead)
        val format = MediaFormat.createAudioFormat(OPUS_MIME, OPUS_SAMPLE_RATE, channels).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(csd0))
            setByteBuffer("csd-1", ByteBuffer.wrap(csd1))
            setByteBuffer("csd-2", ByteBuffer.wrap(csd2))
        }
        val codec = MediaCodec.createDecoderByType(OPUS_MIME)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
        return codec
    }

    private fun makeAudioTrack(sampleRate: Int): AudioTrack {
        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        val minBuffer = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer, sampleRate * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun stopQuietly(codec: MediaCodec) {
        try {
            codec.stop()
        } finally {
            codec.release()
        }
    }
}

// Splits one audio frame's plaintext (repeated u16 BE len | packet) into individual Opus packets.
private fun splitOpusPackets(frame: ByteArray): List<ByteArray> {
    val packets = mutableListOf<ByteArray>()
    var offset = 0
    while (offset + 2 <= frame.size) {
        val len = ((frame[offset].toInt() and 0xFF) shl 8) or (frame[offset + 1].toInt() and 0xFF)
        offset += 2
        if (offset + len > frame.size) break
        packets += frame.copyOfRange(offset, offset + len)
        offset += len
    }
    return packets
}

// Queues one Opus packet into a single decoder input buffer - never split across more than
// one (a packet too large for the buffer is a decoder misconfiguration, so this fails loudly
// rather than silently truncating audio). [presentationTimeUs] is this packet's own position
// in the stream (the TOC durations before it), not wall-clock time: it only needs to be
// monotonic for the decoder to reason about ordering. Bounded: no
// input buffer becoming free for NO_PROGRESS_NS gives up loudly rather than spinning forever
// on a stuck decoder.
private fun feedOpusPacket(codec: MediaCodec, packet: ByteArray, presentationTimeUs: Long) {
    val deadline = System.nanoTime() + NO_PROGRESS_NS
    while (true) {
        val index = codec.dequeueInputBuffer(TIMEOUT_US)
        if (index < 0) {
            check(System.nanoTime() < deadline) { "MediaCodec: no input buffer available" }
            continue
        }
        val buffer = checkNotNull(codec.getInputBuffer(index)) { "MediaCodec: no input buffer at index $index" }
        check(packet.size <= buffer.capacity()) {
            "Opus packet (${packet.size} bytes) exceeds the decoder's input buffer (${buffer.capacity()})"
        }
        buffer.clear()
        buffer.put(packet)
        codec.queueInputBuffer(index, 0, packet.size, presentationTimeUs, 0)
        return
    }
}

// Drains whatever output the decoder has ready, writing decoded PCM straight to [track]
// (dropping it when null: a seek's pre-roll). Returns the number of PCM frames (samples) written. With [waitForOne], keeps polling
// (bounded) until at least one output buffer comes back - one packet in should produce one
// frame of PCM out, though not always synchronously.
private fun drainOpusOutput(codec: MediaCodec, track: AudioTrack?, waitForOne: Boolean): Long {
    val info = MediaCodec.BufferInfo()
    val deadline = System.nanoTime() + NO_PROGRESS_NS
    var got = false
    var framesWritten = 0L
    while (true) {
        val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
        if (index < 0) {
            if (waitForOne && !got && System.nanoTime() < deadline) continue
            return framesWritten
        }
        got = true
        val buffer = codec.getOutputBuffer(index)
        if (buffer != null && info.size > 0 && track != null) {
            val bytes = ByteArray(info.size)
            buffer.position(info.offset)
            buffer.get(bytes)
            track.write(bytes, 0, bytes.size)
            framesWritten += bytes.size / 2 // 16-bit mono: 2 bytes/frame
        }
        codec.releaseOutputBuffer(index, false)
        return framesWritten
    }
}
