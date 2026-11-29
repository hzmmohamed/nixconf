package nixconf.grove.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nixconf.grove.GroveServices

/**
 * Runs sync passes in the background (WorkManager: survives the app being closed, waits for a
 * network). One unique chain, [NAME]: a kick replaces whatever is waiting (a backoff delay
 * included) unless a pass is running, which then just goes round once more; a failed pass
 * appends the next try after the queue's own backoff (30 s doubling to 1 h, protocol §5.4),
 * which WorkManager's built-in backoff (capped at 5 h) can't express.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val sync = GroveServices.of(applicationContext).sync
        running.set(true)
        val result = try {
            var r: PassResult
            do {
                dirty.set(false)
                r = sync.runPass()
            } while (dirty.get() && r == PassResult.Done)
            r
        } finally {
            running.set(false)
        }
        if (result is PassResult.Retry) schedule(applicationContext, result.delayMs, append = true)
        Result.success()
    }

    companion object {
        private const val NAME = "diary-sync"
        private val running = AtomicBoolean(false)
        private val dirty = AtomicBoolean(false)

        fun kick(context: Context, delayMs: Long) {
            if (running.get()) {
                dirty.set(true)
                return
            }
            schedule(context, delayMs, append = false)
        }

        private fun schedule(context: Context, delayMs: Long, append: Boolean) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(NAME, if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request)
        }
    }
}
