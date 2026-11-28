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
private const val SEEK_PREROLL_NS = 80_000_000L
private const val OPUS_MIME = "audio/opus"
private const val TIMEOUT_US = 10_000L
private const val NO_PROGRESS_NS = 1_000_000_000L // ~1 s of no progress before giving up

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
 * play/pause/resume lifetime; only [release] ever closes it. Decoded PCM never touches disk
 * (constraints.md): it goes straight from the decoder's output buffer into [AudioTrack].
 *
 * Audio frame plaintext: Opus frames are repeated `u16 BE len | packet`
 * (DiaryRecording.appendToBuffer); PCM frames are raw PCM16LE, written to the track directly.
 * [positionMs] advances by a fixed 20ms per Opus packet decoded (our encoder's own frame size)
 * or by `bytes/32` per PCM frame (16 kHz mono 16-bit: 32 bytes/ms) - good enough for a
 * progress readout, not a frame-accurate seek.
 */
class OpusPlayer(private val entry: EntryStore.ReadEntry) {
    private val mutablePositionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = mutablePositionMs.asStateFlow()

    /** The entry's own recorded duration (Task 3/7); not recomputed from the stream. */
    val durationMs: Long = entry.entry.durationMs

    private val lock = Object()

    @Volatile private var playing = false

    @Volatile private var released = false
    private var thread: Thread? = null

    fun play() {
        synchronized(lock) {
            if (released) return
            playing = true
            if (thread == null) {
                thread = Thread(::runLoop, "diary-opus-player").apply { isDaemon = true; start() }
            } else {
                lock.notifyAll()
            }
        }
    }

    fun pause() {
        synchronized(lock) { playing = false }
    }

    /** Stops the decode thread and releases the file/track. Idempotent; call once playback is no longer needed. */
    fun release() {
        val t = synchronized(lock) {
            released = true
            playing = false
            lock.notifyAll()
            thread
        }
        try {
            t?.join(2000)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    // Runs on its own thread: opens the audio stream once, decodes frame by frame, parking
    // (without closing the stream or the track) whenever paused.
    private fun runLoop() {
        val track = makeAudioTrack(entry.entry.codec)
        track.play()
        try {
            entry.useAudioFrames { frames ->
                val decoder = if (entry.entry.codec == Codec.opus) makeOpusDecoder() else null
                try {
                    for (frame in frames) {
                        if (!waitWhilePlayable(track)) return@useAudioFrames
                        when {
                            decoder != null -> decodeOpusFrame(frame, decoder, track)
                            else -> {
                                track.write(frame, 0, frame.size)
                                mutablePositionMs.value += frame.size / 32
                            }
                        }
                    }
                } finally {
                    decoder?.let { stopQuietly(it) }
                }
            }
        } catch (e: Exception) {
            DiaryLog.w("entry ${entry.entry.id}: playback stopped (${e.javaClass.simpleName})")
        } finally {
            track.stop()
            track.release()
        }
    }

    // Blocks while paused; returns false once released (the caller must stop, not resume).
    private fun waitWhilePlayable(track: AudioTrack): Boolean {
        synchronized(lock) {
            if (!playing && !released) track.pause()
            while (!playing && !released) lock.wait()
            if (released) return false
            track.play()
            return true
        }
    }

    private fun decodeOpusFrame(frame: ByteArray, decoder: MediaCodec, track: AudioTrack) {
        for (packet in splitOpusPackets(frame)) {
            feedOpusPacket(decoder, packet)
            drainOpusOutput(decoder, track, waitForOne = true)
            mutablePositionMs.value += OPUS_FRAME_MS
        }
    }

    private fun makeOpusDecoder(): MediaCodec {
        val opusHead = Base64.getDecoder().decode(entry.entry.codecConfig.orEmpty())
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

// Queues one Opus packet into the decoder's input buffers, splitting across more than one
// if needed. Bounded: no input buffer becoming free for NO_PROGRESS_NS gives up loudly
// rather than spinning forever on a stuck decoder.
private fun feedOpusPacket(codec: MediaCodec, packet: ByteArray) {
    var offset = 0
    var deadline = System.nanoTime() + NO_PROGRESS_NS
    while (offset < packet.size) {
        val index = codec.dequeueInputBuffer(TIMEOUT_US)
        if (index < 0) {
            check(System.nanoTime() < deadline) { "MediaCodec: no input buffer available" }
            continue
        }
        deadline = System.nanoTime() + NO_PROGRESS_NS
        val buffer = checkNotNull(codec.getInputBuffer(index)) { "MediaCodec: no input buffer at index $index" }
        buffer.clear()
        val toWrite = minOf(packet.size - offset, buffer.capacity())
        buffer.put(packet, offset, toWrite)
        codec.queueInputBuffer(index, 0, toWrite, 0, 0)
        offset += toWrite
    }
}

// Drains whatever output the decoder has ready, writing decoded PCM straight to [track].
// With [waitForOne], keeps polling (bounded) until at least one output buffer comes back -
// one packet in should produce one frame of PCM out, though not always synchronously.
private fun drainOpusOutput(codec: MediaCodec, track: AudioTrack, waitForOne: Boolean) {
    val info = MediaCodec.BufferInfo()
    val deadline = System.nanoTime() + NO_PROGRESS_NS
    var got = false
    while (true) {
        val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
        if (index < 0) {
            if (waitForOne && !got && System.nanoTime() < deadline) continue
            return
        }
        got = true
        val buffer = codec.getOutputBuffer(index)
        if (buffer != null && info.size > 0) {
            val bytes = ByteArray(info.size)
            buffer.position(info.offset)
            buffer.get(bytes)
            track.write(bytes, 0, bytes.size)
        }
        codec.releaseOutputBuffer(index, false)
        return
    }
}
