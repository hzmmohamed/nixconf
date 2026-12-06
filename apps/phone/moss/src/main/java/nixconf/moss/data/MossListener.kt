package nixconf.moss.data

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Moss's notification listener. It exists only because `MediaSessionManager.getActiveSessions`
 * needs a listener owned by the caller (Prune's can't be shared). It never looks at
 * notifications: the callbacks for posted and removed ones are not overridden, and Moss does no
 * work in it. Off until the user grants notification access (Settings → Now playing).
 */
class MossListener : NotificationListenerService() {
    override fun onListenerConnected() {
        state.value = true
    }

    override fun onListenerDisconnected() {
        state.value = false
    }

    override fun onDestroy() {
        state.value = false
        super.onDestroy()
    }

    companion object {
        private val state = MutableStateFlow(false)

        /** Whether the system has the listener bound right now (HyperOS may drop it). */
        val connected: StateFlow<Boolean> = state.asStateFlow()

        fun component(context: Context) = ComponentName(context, MossListener::class.java)

        fun granted(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java)?.isNotificationListenerAccessGranted(component(context)) == true

        /** Asks the system to bind the listener again (granted but dropped). */
        fun rebind(context: Context) {
            runCatching { requestRebind(component(context)) }
        }

        fun settingsIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
