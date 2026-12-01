package nixconf.grove

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Sealing the paper loop's photos into a new entry (the camera's "Read aloud"), as the loop's
 * screen finds it: still [Sealing], or done. [T] is the screen's thumbnail type.
 */
sealed interface PaperSeal<out T> {
    /** Going; each seal has its own instance, so a dropped one can't publish into a later one. */
    class Sealing : PaperSeal<Nothing>

    /** Entry [entryId] made, with [kept] of the shots sealed into it and [notKept] not. */
    data class Sealed<T>(val entryId: String, val kept: Int, val notKept: Int, val thumbs: List<T>) : PaperSeal<T>

    /** No entry could be made; [needsUnlock] when the diary has to be unlocked first. */
    data class Failed(val needsUnlock: Boolean) : PaperSeal<Nothing>
}

/**
 * The paper loop's seal in progress, kept out of the composition ([GroveServices.paperSeals]):
 * a phone turned while it runs recreates the activity, and the new screen then picks up the
 * result instead of losing it (and the entry it made). Main thread.
 */
class PaperSeals<T> {
    private val mutable = MutableStateFlow<PaperSeal<T>?>(null)
    val state: StateFlow<PaperSeal<T>?> = mutable.asStateFlow()

    val sealing: Boolean get() = mutable.value is PaperSeal.Sealing

    /** Starts a seal: its token for [finish], or null while another is still going. */
    fun begin(): PaperSeal.Sealing? {
        if (sealing) return null
        return PaperSeal.Sealing().also { mutable.value = it }
    }

    /** [token]'s result, held until [take]n; false (dropped) when the loop was left since ([cancel]). */
    fun finish(token: PaperSeal.Sealing, result: PaperSeal<T>): Boolean = mutable.compareAndSet(token, result)

    /** Leaving the loop: a seal still going moves nothing on, a result not taken is dropped. */
    fun cancel() {
        mutable.value = null
    }

    /** The finished result, once; null while sealing or when there is none. */
    fun take(): PaperSeal<T>? {
        val v = mutable.value
        if (v == null || v is PaperSeal.Sealing) return null
        return if (mutable.compareAndSet(v, null)) v else null
    }
}
