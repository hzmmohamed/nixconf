package nixconf.grove

import kotlinx.coroutines.CancellationException

/**
 * Adding a batch of shots to an entry one at a time (the Entry screen's Add photo). Pure, so
 * the rule is tested on the JVM: [T] is the screen's shot, [R] what adding one gives back.
 */
object PhotoBatch {
    /**
     * What a batch came to: the shots [added] (with what each gave back), in order; [failure],
     * the exception that stopped it, if any; and [requeue], the shots to add again after the
     * unlock when that failure was the unlock window closing (the one that failed and every one
     * after it), so none are lost. Any other failure requeues nothing: the screen says so.
     */
    data class Result<T, R>(val added: List<Pair<R, T>>, val requeue: List<T>, val failure: Throwable?) {
        val needsUnlock: Boolean get() = requeue.isNotEmpty()
    }

    fun <T, R> addEach(shots: List<T>, needsUnlock: (Throwable) -> Boolean, add: (T) -> R): Result<T, R> {
        val added = mutableListOf<Pair<R, T>>()
        for ((i, shot) in shots.withIndex()) {
            try {
                added += add(shot) to shot
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Result(added, if (needsUnlock(e)) shots.drop(i) else emptyList(), e)
            }
        }
        return Result(added, emptyList(), null)
    }
}
