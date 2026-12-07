package nixconf.phone.speak

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.phone.R

/**
 * Plays one Speak (selection menu or share, via [SpeakActivity]) in the
 * `:tts` process: a media-playback foreground service whose notification has
 * Stop. A new Speak replaces the current one; losing audio focus (a call,
 * another player) stops it. Each finished Speak is measured into [SpeakLog].
 */
class SpeakService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private lateinit var audio: AudioManager
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(ATTRIBUTES)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stopSpeaking()
            }
            .build()
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(AudioManager::class.java)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.speak_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT)
        if (intent?.action != ACTION_SPEAK || text.isNullOrBlank()) {
            stopSpeaking()
            return START_NOT_STICKY
        }
        val startedMs = intent.getLongExtra(EXTRA_STARTED, SystemClock.elapsedRealtime())
        startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            try {
                speak(text, startedMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Shown and logged: a crash here would end the process before any toast.
                Log.e(TAG, "Speak failed", e)
                toast("Speak failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }.also { j -> j.invokeOnCompletion { if (job === j) stopSpeaking() } }
        return START_NOT_STICKY
    }

    private suspend fun speak(text: String, startedMs: Long) {
        val chunks = TextPrep.ramp(TextPrep.chunks(text))
        if (chunks.isEmpty()) return toast("Nothing to read")
        val voice = KokoroVoice.of(this)
        // Loading reads ~100 MB of model: off the main thread.
        val session = withContext(Dispatchers.IO) { voice.open() }
            ?: return toast("Speak's voice is not on the phone yet: open Pollen on Wi-Fi")
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            session.close()
            return toast("Speak: audio is busy")
        }
        val track = audioTrack(session.sampleRate)
        try {
            track.play()
            val stats = speakChunks(
                chunks = chunks,
                sampleRate = session.sampleRate,
                startedMs = startedMs,
                loadMs = session.loadMs,
                synth = { chunk ->
                    val t0 = SystemClock.elapsedRealtime()
                    session.generate(chunk).also {
                        val ms = SystemClock.elapsedRealtime() - t0
                        Log.d(TAG, "chunk ${chunk.length} chars: ${ms} ms for ${it.size * 1000L / session.sampleRate} ms of audio")
                    }
                },
                play = { samples -> write(track, samples) },
                clock = SystemClock::elapsedRealtime,
            )
            // Let the last chunk's buffered audio play out before stopping the track.
            withContext(Dispatchers.IO) { drain(track, stats.audioSec) }
            Log.i(TAG, "Speak (${session.model.voice}): ${stats.describe()}")
            SpeakLog(File(filesDir, "speak")).record(SpeakRun(System.currentTimeMillis(), "speak", session.model.voice, stats))
        } finally {
            track.pause()
            track.flush()
            track.release()
            session.close()
            audio.abandonAudioFocusRequest(focus)
        }
    }

    // In slices, so Stop is heard within ~0.2 s rather than at the end of a chunk.
    private suspend fun write(track: AudioTrack, samples: FloatArray) {
        var at = 0
        while (at < samples.size) {
            currentCoroutineContext().ensureActive()
            val n = minOf(SLICE, samples.size - at)
            val wrote = track.write(samples, at, n, AudioTrack.WRITE_BLOCKING)
            if (wrote < 0) throw IllegalStateException("AudioTrack.write: $wrote")
            at += wrote
        }
    }

    // AudioTrack's playback head counts frames actually played (wraps as an unsigned 32-bit int).
    private suspend fun drain(track: AudioTrack, audioSec: Double) {
        val frames = (audioSec * track.sampleRate).toLong()
        val deadline = SystemClock.elapsedRealtime() + 2_000 + (audioSec * 1000).toLong()
        while ((track.playbackHeadPosition.toLong() and 0xffffffffL) < frames && SystemClock.elapsedRealtime() < deadline) {
            delay(50)
        }
    }

    private fun audioTrack(sampleRate: Int): AudioTrack {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        // Half a second of buffer: room for a chunk boundary without a click.
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(ATTRIBUTES)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(min, sampleRate * 4 / 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun stopSpeaking() {
        job?.cancel()
        job = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(
            this, 0, Intent(this, SpeakService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_speak)
            .setContentTitle(getString(R.string.speak_label))
            .setContentText("Reading the selected text aloud")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null as Icon?, "Stop", stop).build())
            .setDeleteIntent(stop)
            .build()
    }

    companion object {
        private const val TAG = "PollenSpeak"
        private const val CHANNEL = "speak"
        private const val ID = 3
        private const val ACTION_SPEAK = "nixconf.phone.speak.SPEAK"
        private const val ACTION_STOP = "nixconf.phone.speak.STOP"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_STARTED = "startedMs"
        private const val SLICE = 4096

        private val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        /** Starts speaking [text] (replacing any current Speak); [startedMs] is elapsedRealtime of the user's tap. */
        fun speak(context: Context, text: String, startedMs: Long) {
            val intent = Intent(context, SpeakService::class.java)
                .setAction(ACTION_SPEAK)
                .putExtra(EXTRA_TEXT, text)
                .putExtra(EXTRA_STARTED, startedMs)
            try {
                context.startForegroundService(intent)
            } catch (e: ForegroundServiceStartNotAllowedException) {
                Toast.makeText(context, "Speak could not start: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
