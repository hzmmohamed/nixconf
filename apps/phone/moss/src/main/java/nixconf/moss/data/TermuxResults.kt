package nixconf.moss.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** The outcome of a background Termux command (audit F5): ssh's exit code, in words. */
data class TermuxResult(val id: String, val ok: Boolean, val problem: String)

/** Exit code / Termux error → the snackbar's words. ssh returns 255 when it can't connect. */
fun describe(exitCode: Int?, termuxErr: Int?, stderr: String?): Pair<Boolean, String> = when {
    termuxErr != null && termuxErr != -1 && termuxErr != 0 -> false to "Termux refused it (allow-external-apps?)"
    exitCode == null -> false to "no result"
    exitCode == 0 -> true to ""
    exitCode == 255 -> false to "butternut didn't answer"
    else -> false to (stderr?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(80) ?: "failed (exit $exitCode)")
}

object TermuxResults {
    private val _flow = MutableSharedFlow<TermuxResult>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val flow: SharedFlow<TermuxResult> = _flow

    fun post(r: TermuxResult) {
        _flow.tryEmit(r)
    }
}

/** Receives Termux's RUN_COMMAND result (the PendingIntent Launch.kt passes); not exported. */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val bundle = intent.getBundleExtra("result")
        val exit = bundle?.takeIf { it.containsKey("exitCode") }?.getInt("exitCode")
        val err = bundle?.takeIf { it.containsKey("err") }?.getInt("err")
        val (ok, problem) = describe(exit, err, bundle?.getString("stderr"))
        TermuxResults.post(TermuxResult(id, ok, problem))
    }

    companion object {
        const val EXTRA_ID = "nixconf.moss.COMMAND_ID"
    }
}
