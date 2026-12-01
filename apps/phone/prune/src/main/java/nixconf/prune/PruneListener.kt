package nixconf.prune

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Prune's notification listener. It exists only for the channel APIs: with a companion-device
 * association (Access), a connected listener may read and update **other apps'** notification
 * channels (`getNotificationChannels`, `updateNotificationChannel`; Android 14's
 * NotificationManagerService.verifyPrivilegedListener). It never looks at posted
 * notifications: the callbacks for them are not overridden.
 */
class PruneListener : NotificationListenerService() {
    override fun onListenerConnected() {
        state.value = this
    }

    override fun onListenerDisconnected() {
        if (state.value === this) state.value = null
    }

    override fun onDestroy() {
        if (state.value === this) state.value = null
        super.onDestroy()
    }

    companion object {
        // Cleared on disconnect and destroy: the service is held only while the system binds it.
        @android.annotation.SuppressLint("StaticFieldLeak")
        private val state = MutableStateFlow<PruneListener?>(null)

        /** The bound listener while the system has it connected. */
        val connected: StateFlow<PruneListener?> = state.asStateFlow()

        fun component(context: Context) = ComponentName(context, PruneListener::class.java)

        /** Asks the system to bind the listener again (after access was granted, or HyperOS dropped it). */
        fun rebind(context: Context) {
            runCatching { requestRebind(component(context)) }
        }
    }
}
