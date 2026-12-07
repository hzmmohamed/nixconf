package nixconf.phone.speak

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock

/**
 * "Speak" in Android's text-selection menu (ACTION_PROCESS_TEXT) and in the
 * share sheet (ACTION_SEND, text/plain): hands the chosen text to
 * [SpeakService] and closes at once, with no UI. It reads only the text it
 * is given, never returns text (the selection is left as it was), and keeps
 * nothing.
 */
class SpeakActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val startedMs = SystemClock.elapsedRealtime()
        val text = when (intent?.action) {
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
            Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            else -> null
        }?.toString()
        if (!text.isNullOrBlank()) SpeakService.speak(this, text, startedMs)
        // No setResult: a process-text caller gets nothing back to replace the selection with.
        finish()
    }
}
