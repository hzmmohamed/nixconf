package nixconf.phone.diary

import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Opus always decodes at 48 kHz regardless of the input rate recorded in OpusHead (RFC 7845);
// pcm_s16le was recorded (and must be played back) at the encoder's own rate.
private const val OPUS_SAMPLE_RATE = 48000
private const val PCM_SAMPLE_RATE = 16000
private const val OPUS_FRAME_MS = 20L // our encoder's frame size (OpusEncoder.kt)
private const val OPUS_FRAME_US = OPUS_FRAME_MS * 1000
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
 * by [play] and parked (never torn down) by [pause] - [entry]'s file stays open for the whole
 * play/pause/resume lifetime; only reaching the end of the audio, or [release], ever closes it.
 * Decoded PCM never touches disk (constraints.md): it goes straight from the decoder's output
 * buffer into [AudioTrack].
 *
 * Audio frame plaintext: Opus frames are repeated `u16 BE len | packet`
 * (DiaryRecording.appendToBuffer) - one frame may hold several 20ms packets, but one *packet*
 * is always exactly one MediaCodec input buffer (never split across more than one: a packet
 * too large for the buffer is a decoder misconfiguration, not something to silently truncate).
 * PCM frames are raw PCM16LE, written to the track directly.
 *
 * [positionMs] advances by a fixed 20ms per Opus packet decoded (our encoder's own frame size)
 * or by `bytes/32` per PCM frame (16 kHz mono 16-bit: 32 bytes/ms) - good enough for a progress
 * readout, not a frame-accurate seek (seeking isn't supported - R27). [playing] follows what
 * the player is actually doing: true once [play] has a decode thread running, false on
 * [pause], on reaching the end of the audio (at which point [positionMs] resets to 0 too - a
 * later [play] starts over from the beginning, there being nothing else to resume), or on any
 * failure setting up playback (never crashes the process - R: "failures end playback cleanly").
 */
class OpusPlayer(private val entry: EntryStore.ReadEntry) {
    private val mutablePositionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = mutablePositionMs.asStateFlow()

    private val mutablePlaying = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = mutablePlaying.asStateFlow()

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

    /** The entry's own recorded duration (Task 3/7); not recomputed from the stream. */
    val durationMs: Long = entry.entry.durationMs

    private val lock = Object()

    @Volatile private var wantsPlaying = false

    @Volatile private var released = false
    private var thread: Thread? = null

    fun play() {
        synchronized(lock) {
            if (released) return
            wantsPlaying = true
            mutablePlaying.value = true
            if (thread == null) {
                mutablePositionMs.value = 0L // a previous run reached the end and cleared itself out
                mutableError.value = null // a fresh attempt - e.g. after onRequestUnlock() succeeded - starts clean
                thread = Thread(::runLoop, "diary-opus-player").apply { isDaemon = true; start() }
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

    // Runs on its own thread: opens the audio stream once, decodes frame by frame, parking
    // (without closing the stream or the track) whenever paused. Every failure is caught here -
    // AudioTrack/MediaCodec construction included - so a playback problem ends playback
    // cleanly (playing -> false) instead of ever taking the process down with an uncaught
    // exception on this thread.
    private fun runLoop() {
        try {
            runLoopBody()
        } catch (e: Exception) {
            DiaryLog.w("entry ${entry.entry.id}: playback stopped (${e.javaClass.simpleName})")
            mutableError.value = e
        } finally {
            synchronized(lock) {
                thread = null
                wantsPlaying = false
                mutablePlaying.value = false
            }
        }
    }

    private fun runLoopBody() {
        val codec = entry.entry.codec
        val opusHead = if (codec == Codec.opus) Base64.getDecoder().decode(entry.entry.codecConfig.orEmpty()) else null
        if (opusHead != null) {
            // Our own encoder only ever produces mono (OpusEncoder.kt); anything else is a
            // format this player doesn't know how to map to an AudioTrack channel mask - fail
            // cleanly rather than guess.
            check(channelCountOf(opusHead) == 1) { "OpusPlayer supports mono only (got ${channelCountOf(opusHead)} channels)" }
        }
        val track = makeAudioTrack(codec)
        try {
            track.play()
            var framesWritten = 0L
            var naturalEnd = true
            entry.useAudioFrames { frames ->
                val decoder = opusHead?.let(::makeOpusDecoder)
                try {
                    var packetsFed = 0L
                    for (frame in frames) {
                        if (!waitWhilePlayable(track)) {
                            naturalEnd = false // released mid-stream: skip the tail drain below
                            return@useAudioFrames
                        }
                        framesWritten += when {
                            decoder != null -> decodeOpusFrame(frame, decoder, track, packetsFed++)
                            else -> {
                                track.write(frame, 0, frame.size)
                                mutablePositionMs.value += frame.size / 32
                                (frame.size / 2).toLong() // 16-bit mono: 2 bytes/frame
                            }
                        }
                    }
                } finally {
                    decoder?.let { stopQuietly(it) }
                }
            }
            // Natural end of the audio (not a mid-stream release): AudioTrack.write() only
            // queues data - stopping right away would cut off whatever's still buffered in the
            // track, dropping the last ~1s. Wait (bounded) for the hardware to actually catch up.
            if (naturalEnd) drainAudioTrackTail(track, framesWritten)
        } finally {
            // stop() and release() each in their own try: if makeAudioTrack()/track.play()
            // above never actually got the track into STATE_INITIALIZED, stop() throws - and
            // without its own try, that exception would skip release() entirely and leak the
            // native track.
            try {
                if (track.state == AudioTrack.STATE_INITIALIZED) track.stop()
            } catch (e: Exception) {
                DiaryLog.w("entry ${entry.entry.id}: AudioTrack.stop() failed (${e.javaClass.simpleName})")
            }
            try {
                track.release()
            } catch (e: Exception) {
                DiaryLog.w("entry ${entry.entry.id}: AudioTrack.release() failed (${e.javaClass.simpleName})")
            }
        }
    }

    // Blocks while paused (actually pausing the AudioTrack too, so playback doesn't just run
    // on until its hardware buffer underruns); returns false once released (the caller must
    // stop, not resume).
    private fun waitWhilePlayable(track: AudioTrack): Boolean {
        synchronized(lock) {
            if (!wantsPlaying && !released) track.pause()
            while (!wantsPlaying && !released) lock.wait()
            if (!released) track.play()
            return !released
        }
    }

    // Bounded wait for AudioTrack's hardware position to reach what was actually written,
    // so the player's own stop() doesn't cut off buffered-but-not-yet-played audio. Honours
    // both release() (stop waiting at once - there's nothing left to play out for) and pause()
    // (actually pause the track and stop waiting - a Pause tapped during this last ~1s must
    // silence audio immediately, not let it keep playing out to the end regardless).
    private fun drainAudioTrackTail(track: AudioTrack, framesWritten: Long) {
        val deadline = System.nanoTime() + TAIL_DRAIN_TIMEOUT_NS
        while (track.playbackHeadPosition.toLong() < framesWritten && System.nanoTime() < deadline) {
            synchronized(lock) {
                if (released) return
                if (!wantsPlaying) {
                    track.pause()
                    return
                }
            }
            Thread.sleep(20)
        }
    }

    // Returns the number of PCM frames (samples) this Opus packet decoded to, so the caller
    // can track AudioTrack's expected playbackHeadPosition for the tail drain.
    private fun decodeOpusFrame(frame: ByteArray, decoder: MediaCodec, track: AudioTrack, packetsAlreadyFed: Long): Long {
        var decodedFrames = 0L
        var index = packetsAlreadyFed
        for (packet in splitOpusPackets(frame)) {
            feedOpusPacket(decoder, packet, index * OPUS_FRAME_US)
            decodedFrames += drainOpusOutput(decoder, track, waitForOne = true)
            mutablePositionMs.value += OPUS_FRAME_MS
            index++
        }
        return decodedFrames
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

    private fun makeAudioTrack(codec: Codec?): AudioTrack {
        val sampleRate = if (codec == Codec.opus) OPUS_SAMPLE_RATE else PCM_SAMPLE_RATE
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
// in the stream (index * 20ms), not wall-clock time: it only needs to be monotonic for the
// decoder to reason about ordering, which the frame index already guarantees. Bounded: no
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

// Drains whatever output the decoder has ready, writing decoded PCM straight to [track].
// Returns the number of PCM frames (samples) written. With [waitForOne], keeps polling
// (bounded) until at least one output buffer comes back - one packet in should produce one
// frame of PCM out, though not always synchronously.
private fun drainOpusOutput(codec: MediaCodec, track: AudioTrack, waitForOne: Boolean): Long {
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
        if (buffer != null && info.size > 0) {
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
