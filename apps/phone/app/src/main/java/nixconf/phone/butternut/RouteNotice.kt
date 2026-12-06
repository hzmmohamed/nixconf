package nixconf.phone.butternut

import nixconf.core.fleet.Route
import nixconf.core.fleet.RouteClient
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.app.Notification
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nixconf.phone.AppServices
import nixconf.phone.R

/**
 * The silent notice while butternut reaches this phone over a costly route
 * (decision 8C). Event-driven: a network callback registered with a
 * PendingIntent (it outlives the app's process) fires [RouteReceiver] on
 * every network change, which fetches /routes once and posts or clears the
 * notice. No polling.
 */
object RouteNotice {
    private const val CHANNEL = "butternut-route"
    private const val ID = 4201

    fun watch(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(context, RouteReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        try {
            cm.registerNetworkCallback(request, pi) // same PendingIntent: replaces, never piles up
        } catch (e: RuntimeException) {
            // too many requests or no permission: the tile still works
        }
    }

    fun update(context: Context, route: Route?) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        when (noticeAction(route)) {
            NoticeAction.KEEP -> return
            NoticeAction.CANCEL -> {
                nm.cancel(ID)
                return
            }
            NoticeAction.POST -> Unit
        }
        if (route == null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.butternut_notice_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(nixconf.core.R.drawable.ic_warning)
            .setContentTitle(context.getString(R.string.butternut_notice_title))
            .setContentText(noticeText(route))
            .setStyle(Notification.BigTextStyle().bigText(noticeText(route)))
            .setOnlyAlertOnce(true)
            .setOngoing(false)
            .build()
        try {
            nm.notify(ID, n)
        } catch (e: SecurityException) {
            // notifications not allowed: nothing to do
        }
    }
}

/** Within a background receiver's goAsync() budget. */
private const val RETRY_MS = 8_000L

class RouteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = AppServices.of(context)
        app.scope.launch {
            try {
                val client = RouteClient(app.http, ROUTES_URL)
                val first = client.fetch()
                RouteNotice.update(context, first)
                if (needsRetry(first)) {
                    delay(RETRY_MS) // Tailscale re-handshakes after the switch
                    RouteNotice.update(context, client.fetch())
                }
            } finally {
                pending.finish()
            }
        }
    }
}
