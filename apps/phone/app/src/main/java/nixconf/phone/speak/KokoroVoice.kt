package nixconf.phone.speak

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.Closeable
import java.io.File
import java.io.IOException
import nixconf.phone.model.ModelDownloader
import nixconf.phone.profile.ProfileStore
import nixconf.phone.profile.TtsModel
import okhttp3.OkHttpClient

/**
 * The Speak voice in the `:tts` process (Speak and the system engine share
 * it): Kokoro through sherpa-onnx, configured as on the laptops
 * (speak-selection.py), with the speaker the profile names (from the flake's
 * ttsModels). Loaded on first use, released after [IDLE_MS] unused. Nothing
 * here falls back to another voice: without the model, [open] is null.
 */
class KokoroVoice private constructor(context: Context) {
    private val filesDir = context.filesDir
    private val profiles = ProfileStore(File(filesDir, "profile"), { throw IOException("the :tts process never fetches") }, System::currentTimeMillis)

    // Only isReady/voiceDir are used here (no network); the main process downloads.
    private val models = ModelDownloader(OkHttpClient(), File(filesDir, "models")) { false }

    private val lock = Any()
    private val generating = Any()
    private var tts: OfflineTts? = null
    private var loadedFrom: File? = null
    private var users = 0
    private val handler = Handler(Looper.getMainLooper())
    private val releaser = Runnable { synchronized(lock) { if (users == 0) releaseLocked() } }

    /** The profile's voice if it is fully on the phone. */
    fun installed(): TtsModel? = profiles.cached()?.tts?.takeIf(models::isReady)

    /** The voice for one utterance (close it after); null while the model is not on the phone. */
    fun open(): Session? = synchronized(lock) {
        val model = installed() ?: return null
        val dir = models.voiceDir(model)
        handler.removeCallbacks(releaser)
        val t0 = SystemClock.elapsedRealtime()
        val engine = tts.takeIf { loadedFrom == dir || users > 0 } ?: load(dir, model)
        users++
        Session(engine, model, SystemClock.elapsedRealtime() - t0)
    }

    private fun load(dir: File, model: TtsModel): OfflineTts {
        releaseLocked()
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = File(dir, model.model).path,
                    voices = File(dir, "voices.bin").path,
                    tokens = File(dir, "tokens.txt").path,
                    dataDir = File(dir, "espeak-ng-data").path,
                    lexicon = File(dir, "lexicon-us-en.txt").path,
                    dictDir = File(dir, "dict").path,
                ),
                numThreads = THREADS,
                provider = "cpu",
            ),
        )
        return OfflineTts(null, config).also {
            tts = it
            loadedFrom = dir
        }
    }

    private fun releaseLocked() {
        tts?.release()
        tts = null
        loadedFrom = null
    }

    inner class Session internal constructor(
        private val engine: OfflineTts,
        val model: TtsModel,
        /** Time this open spent loading the model (0 when it was loaded). */
        val loadMs: Long,
    ) : Closeable {
        val sampleRate: Int = engine.sampleRate()
        private var closed = false

        /** Samples (float, mono, [sampleRate]) of [text] at [speed] (1 = the model's pace). */
        fun generate(text: String, speed: Float = 1f): FloatArray =
            synchronized(generating) { engine.generate(text, model.speaker, speed).samples }

        override fun close() = synchronized(lock) {
            if (closed) return
            closed = true
            if (--users == 0) handler.postDelayed(releaser, IDLE_MS)
        }
    }

    companion object {
        /** The tree Speak loads from [model]'s archive (as the laptops' derivation copies, modules/tts-models.nix). */
        fun files(model: TtsModel) = setOf(model.model, "voices.bin", "tokens.txt", "espeak-ng-data", "lexicon-us-en.txt", "dict")

        /** As on the laptops (preferences.speak-selection.threads). */
        const val THREADS = 4
        const val IDLE_MS = 5 * 60_000L

        @Volatile private var instance: KokoroVoice? = null

        fun of(context: Context): KokoroVoice = instance ?: synchronized(this) {
            instance ?: KokoroVoice(context.applicationContext).also { instance = it }
        }
    }
}
