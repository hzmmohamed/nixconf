package nixconf.core.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// The microphone: 16 kHz mono PCM16 from AudioRecord ([source], VOICE_RECOGNITION by default -
// the source tuned for speech), written to the draft's WAV on a thread of its own
// and fsynced every 2 s, so a killed app loses at most that much. Each read
// also goes to the tap (the segmenter's queue), after the WAV.
// [mode] PHONE pins the phone's own mic (a headset's would win otherwise);
// [routed] is the mic Android actually records from, while recording. Grove's
// recorder has no mic chip: no [inputs], and AUTO always.
// The caller holds RECORD_AUDIO (the keyboard checks before starting).
class Recorder(
    private val inputs: MicInputs? = null,
    private val mode: () -> MicMode = { MicMode.AUTO },
    private val sampleRate: Int = 16000,
    private val audioManager: AudioManager? = null,
) : AudioSource {
    /** See [AudioSource.onLost]. Needs [audioManager] for the silenced-capture signal; read errors fire it either way. */
    @Volatile override var onLost: (() -> Unit)? = null

    private val lostFired = AtomicBoolean(false)

    private fun lost() {
        if (running && lostFired.compareAndSet(false, true)) onLost?.invoke()
    }

    // Another app with a higher claim on the mic (a call, another recorder) doesn't make
    // read() fail: Android keeps our AudioRecord and feeds it silence, flagging the client as
    // silenced. That callback is the reliable signal; read errors (dead object, invalid
    // operation) are the backstop for the cases where the record really was torn down.
    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            val id = record?.audioSessionId ?: return
            if (isSilenced(configs.map { it.clientAudioSessionId to it.isClientSilenced }, id)) lost()
        }
    }

    private val mutableLevel = MutableStateFlow(0f)
    override val level: StateFlow<Float> = mutableLevel.asStateFlow()

    private val mutableRouted = MutableStateFlow<MicInput?>(null)

    /** The mic being recorded from; null when not recording (or not known yet). */
    val routed: StateFlow<MicInput?> = mutableRouted.asStateFlow()

    private val onRouting = AudioRouting.OnRoutingChangedListener { mutableRouted.value = routedInput(it) }

    /**
     * Which `MediaRecorder.AudioSource` the next [start] requests - read once, at that call;
     * changing it mid-recording has no effect until the next one. Dictation never touches this
     * (stays VOICE_RECOGNITION); Grove's diary service sets it to VOICE_COMMUNICATION on its own
     * `Recorder` instance when [MicRoute.preferEarbuds] found an earbud mic
     * to route to - VOICE_RECOGNITION tends to ignore a routed Bluetooth SCO/BLE input.
     */
    var source: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION

    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile private var running = false

    @SuppressLint("MissingPermission")
    override fun start(out: PcmSink, tap: ((ShortArray, Int) -> Unit)?) {
        check(record == null) { "already recording" }
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) throw IOException("microphone does not support $sampleRate Hz mono")
        val rec = AudioRecord(
            source,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, sampleRate), // ≥ 0.5 s of slack
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IOException("microphone unavailable")
        }
        rec.setPreferredDevice(preferred())
        lostFired.set(false)
        rec.addOnRoutingChangedListener(onRouting, Handler(Looper.getMainLooper()))
        rec.startRecording()
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            rec.removeOnRoutingChangedListener(onRouting)
            rec.release()
            throw IOException("microphone busy")
        }
        mutableRouted.value = routedInput(rec)
        record = rec
        running = true
        audioManager?.registerAudioRecordingCallback(recordingCallback, Handler(Looper.getMainLooper()))
        thread = Thread({ loop(rec, out, tap) }, "recorder").apply { start() }
    }

    override fun stop() {
        val rec = record ?: return
        running = false
        audioManager?.unregisterAudioRecordingCallback(recordingCallback)
        rec.stop()
        // A sink (e.g. DiaryRecording) may call stop() from inside its own
        // write()/flush() on a storage failure - that runs on this recorder
        // thread, so joining it here would be a self-join deadlock. Only
        // join when called from elsewhere (the normal case).
        if (Thread.currentThread() !== thread) thread?.join()
        rec.removeOnRoutingChangedListener(onRouting)
        rec.release()
        record = null
        thread = null
        mutableLevel.value = 0f
        mutableRouted.value = null
    }

    /** The mic chip was tapped: a running recording moves to the mic [mode] now asks for. */
    fun reroute() {
        record?.setPreferredDevice(preferred())
    }

    private fun preferred() = if (mode() == MicMode.PHONE) inputs?.builtin() else null

    private fun routedInput(routing: AudioRouting): MicInput? = routing.routedDevice?.let(MicInputs::micInput)

    private fun loop(rec: AudioRecord, out: PcmSink, tap: ((ShortArray, Int) -> Unit)?) {
        val buf = ShortArray(sampleRate / 10)
        var lastFlush = SystemClock.elapsedRealtime()
        try {
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) {
                    lost()
                    break
                }
                if (n == 0) continue
                out.write(buf, n)
                tap?.invoke(buf, n)
                mutableLevel.value = level(buf, n)
                val now = SystemClock.elapsedRealtime()
                if (now - lastFlush >= FLUSH_MS) {
                    out.flush()
                    lastFlush = now
                }
            }
            // What stop() let through (read() returns what is buffered).
            out.flush()
        } catch (e: IOException) {
            // Disk full or the like: what was flushed stays in the draft.
        }
    }

    // RMS as 0..1, scaled so normal speech fills most of the bar.
    private fun level(buf: ShortArray, n: Int): Float {
        var sum = 0.0
        for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
        return (sqrt(sum / n) / 32768 * 6).toFloat().coerceIn(0f, 1f)
    }

    internal companion object {
        /** Whether the capture of [session] is among [configs] (session id to silenced) and silenced. */
        fun isSilenced(configs: List<Pair<Int, Boolean>>, session: Int): Boolean =
            configs.any { (id, silenced) -> id == session && silenced }


        const val FLUSH_MS = 2000L
    }
}
