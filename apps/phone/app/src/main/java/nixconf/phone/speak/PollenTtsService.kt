package nixconf.phone.speak

import android.media.AudioFormat
import android.os.SystemClock
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking

/**
 * Pollen as a system TTS engine (in the `:tts` process): one voice, the
 * profile's (af_river, en-US, offline), through the same cleanup and chunks
 * as Speak. Before the model is on the phone it reports missing data and
 * speaks nothing: never another voice.
 */
class PollenTtsService : TextToSpeechService() {
    private val voice by lazy { KokoroVoice.of(this) }

    @Volatile private var stopped = false

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        if (!isEnglish(lang)) return TextToSpeech.LANG_NOT_SUPPORTED
        if (voice.installed() == null) return TextToSpeech.LANG_MISSING_DATA
        return if (country.isNullOrEmpty() || country.equals(COUNTRY, ignoreCase = true)) {
            TextToSpeech.LANG_COUNTRY_AVAILABLE
        } else {
            TextToSpeech.LANG_AVAILABLE
        }
    }

    override fun onGetLanguage(): Array<String> = arrayOf(LANGUAGE, COUNTRY, "")

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int =
        onIsLanguageAvailable(lang, country, variant)

    override fun onGetVoices(): List<Voice> {
        val model = voice.installed() ?: return emptyList()
        return listOf(voiceOf(model.voice))
    }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? =
        if (isEnglish(lang)) voice.installed()?.voice else null

    override fun onIsValidVoiceName(voiceName: String?): Int =
        if (voiceName != null && voiceName == voice.installed()?.voice) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String?): Int = onIsValidVoiceName(voiceName)

    override fun onStop() {
        stopped = true
    }

    // A failure is reported to the caller and logged, never a dead `:tts` process.
    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        try {
            synthesize(request, callback)
        } catch (e: Throwable) {
            Log.e(TAG, "synthesis failed", e)
            callback.error(TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    private fun synthesize(request: SynthesisRequest, callback: SynthesisCallback) {
        stopped = false
        val startedMs = SystemClock.elapsedRealtime()
        val chunks = TextPrep.ramp(TextPrep.chunks(request.charSequenceText?.toString().orEmpty()))
        val session = voice.open()
        if (session == null) {
            callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET)
            return
        }
        session.use {
            if (chunks.isEmpty()) {
                // Nothing speakable (only symbols): a valid, silent utterance.
                callback.start(it.sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1)
                callback.done()
                return
            }
            // speechRate: 100 is normal.
            val speed = (request.speechRate / 100f).coerceIn(0.5f, 3f)
            if (callback.start(it.sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return
            // The framework queues only ~0.5 s ahead of playback (audioAvailable blocks
            // past that), so the next chunk is synthesized while this one is fed.
            val stats = try {
                runBlocking {
                    speakChunks(
                        chunks = chunks,
                        sampleRate = it.sampleRate,
                        startedMs = startedMs,
                        loadMs = it.loadMs,
                        synth = { chunk -> if (stopped) throw Stopped() else it.generate(chunk, speed) },
                        play = { samples -> if (!feed(callback, toPcm16(samples))) throw Stopped() },
                        clock = SystemClock::elapsedRealtime,
                    )
                }
            } catch (e: Stopped) {
                return
            }
            callback.done()
            Log.i(TAG, "engine (${it.model.voice}): ${stats.describe()}")
            SpeakLog(File(filesDir, "speak")).record(SpeakRun(System.currentTimeMillis(), "engine", it.model.voice, stats))
        }
    }

    /** onStop, or the framework refused audio: the utterance ends without done(). */
    private class Stopped : Exception()

    private fun feed(callback: SynthesisCallback, pcm: ByteArray): Boolean {
        val max = callback.maxBufferSize
        var at = 0
        while (at < pcm.size) {
            if (stopped) return false
            val n = minOf(max, pcm.size - at)
            if (callback.audioAvailable(pcm, at, n) != TextToSpeech.SUCCESS) return false
            at += n
        }
        return true
    }

    private fun voiceOf(name: String) = Voice(
        name,
        Locale.US,
        Voice.QUALITY_HIGH,
        Voice.LATENCY_NORMAL,
        false,
        emptySet(),
    )

    private fun isEnglish(lang: String?) = lang != null && (lang.equals(LANGUAGE, true) || lang.equals("en", true))

    companion object {
        private const val TAG = "PollenSpeak"

        // ISO 639-2 / 3166-1 alpha-3, as TextToSpeechService speaks them.
        private const val LANGUAGE = "eng"
        private const val COUNTRY = "USA"
    }
}
