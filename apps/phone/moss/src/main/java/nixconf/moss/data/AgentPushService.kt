package nixconf.moss.data

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nixconf.core.fleet.Fleet
import nixconf.core.fleet.host
import nixconf.core.fleet.load
import nixconf.core.fleet.service
import nixconf.moss.HomeActivity
import nixconf.moss.R
import nixconf.moss.model.AgentPush
import nixconf.moss.model.NtfyEvent
import nixconf.moss.model.PushKind
import nixconf.moss.model.PushState
import nixconf.moss.model.backoffMs
import okhttp3.Call

/** Tailnet off: look again this often even if no network change wakes the loop. */
private const val TAILNET_RECHECK_MS = 5 * 60_000L
private const val ONGOING_ID = 1
private const val PUSH_ID = 2

private const val CH_LISTENER = "agents_listener"
private const val CH_INPUT = "agents_input"
private const val CH_DONE = "agents_done"
private const val CH_HOST = "fleet_alerts"

private fun Fleet.anyUrl(service: String) = hosts.firstNotNullOfOrNull { it.service(service)?.url }

/**
 * Agent pushes in the background: a foreground service holding butternut's ntfy stream
 * (the registry's `ntfy` service, fleet.json) and posting each push as a Moss notification.
 * Waits quietly while the tailnet is down, reconnects with `since=` where it stopped, dedupes
 * by message id across reconnects and restarts (Prefs). Settings → Agent notifications turns
 * it off; AgentPushBoot starts it again after a reboot or an update.
 */
class AgentPushService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private val kick = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var call: Call? = null
    private lateinit var cm: ConnectivityManager
    private lateinit var nm: NotificationManager

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) {
            kick.trySend(Unit)
        }

        override fun onLost(n: Network) {
            // The stream may have gone with it: don't wait 2 min for the read to time out.
            call?.cancel()
            kick.trySend(Unit)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        cm = getSystemService(ConnectivityManager::class.java)
        nm = getSystemService(NotificationManager::class.java)
        channels(this)
        // Every network, the VPN (Tailscale) included.
        val all = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        runCatching { cm.registerNetworkCallback(all, network) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Within 5 s of startForegroundService, even when about to stop.
        startForeground(ONGOING_ID, ongoing("Connecting"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        val topic = topic(this)
        if (!Prefs(this).agentPushes || topic == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (loop == null) loop = scope.launch { listen(topic) }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        call?.cancel()
        runCatching { cm.unregisterNetworkCallback(network) }
        super.onDestroy()
    }

    private suspend fun listen(topic: String) {
        val prefs = Prefs(this)
        val state = PushState(prefs.pushSeen, prefs.pushThrough)
        val http = ntfyClient()
        var failures = 0
        while (scope.isActive) {
            if (vpnUp(cm) == false) {
                status("Waiting for the tailnet")
                waitKick(TAILNET_RECHECK_MS)
                continue
            }
            try {
                readNtfy(http, topic, state.since(), { call = it }) { e ->
                    if (e is NtfyEvent.Open) {
                        failures = 0
                        status("Listening")
                    }
                    state.accept(e)?.let { p ->
                        post(p)
                        prefs.pushSeen = state.seen.toList()
                        prefs.pushThrough = state.through
                    }
                }
            } catch (_: IOException) {
                // Unreachable, timed out or cancelled on a network change: back off and retry.
            }
            failures++
            status("Reconnecting")
            waitKick(backoffMs(failures))
        }
    }

    /** Sleeps up to [ms], or until a network change. */
    private suspend fun waitKick(ms: Long) {
        if (ms > 0) withTimeoutOrNull(ms) { kick.receive() }
    }

    private fun status(text: String) = nm.notify(ONGOING_ID, ongoing(text))

    private fun ongoing(text: String): Notification = Notification.Builder(this, CH_LISTENER)
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle("Agent notifications")
        .setContentText(text)
        .setOngoing(true)
        .setShowWhen(false)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, HomeActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()

    private fun post(p: AgentPush) {
        val n = Notification.Builder(this, channelOf(p.kind))
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(p.title)
            .setContentText(p.text)
            .setStyle(Notification.BigTextStyle().bigText(p.text))
            .setSubText(p.host)
            .setWhen(p.time * 1000)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setCategory(if (p.kind == PushKind.HOST) Notification.CATEGORY_STATUS else Notification.CATEGORY_MESSAGE)
            .setContentIntent(PendingIntent.getActivity(this, 1, openT3(this), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        nm.notify(p.key, PUSH_ID, n)
    }

    companion object {
        /** Whether this process has the listener up (HomeActivity starts it when it isn't). */
        @Volatile var running = false
            private set

        fun topic(context: Context): String? = Fleet.load(context).anyUrl("ntfy")

        /** The AGENTS hint's target: T3 on butternut, else any T3, else Moss. */
        fun openT3(context: Context): Intent {
            val fleet = Fleet.load(context)
            val url = fleet.host("butternut")?.service("t3")?.url ?: fleet.anyUrl("t3")
            return if (url != null) Intent(Intent.ACTION_VIEW, Uri.parse(url)) else Intent(context, HomeActivity::class.java)
        }

        private fun channelOf(kind: PushKind) = when (kind) {
            PushKind.INPUT -> CH_INPUT
            PushKind.DONE -> CH_DONE
            PushKind.HOST -> CH_HOST
        }

        fun channels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannels(
                listOf(
                    NotificationChannel(CH_INPUT, "Agent needs input", NotificationManager.IMPORTANCE_HIGH)
                        .apply { description = "A T3 / Claude thread is waiting for you" },
                    NotificationChannel(CH_DONE, "Agent done", NotificationManager.IMPORTANCE_DEFAULT)
                        .apply { description = "A T3 / Claude turn that ran a while has finished" },
                    NotificationChannel(CH_HOST, "Host alerts", NotificationManager.IMPORTANCE_DEFAULT)
                        .apply { description = "A host is up after a boot, or running hot" },
                    NotificationChannel(CH_LISTENER, "Listener", NotificationManager.IMPORTANCE_MIN)
                        .apply {
                            description = "The quiet line Android needs while Moss listens"
                            setShowBadge(false)
                        },
                ),
            )
        }

        /** Starts the listener when it's on and not running; quiet if Android refuses. */
        fun start(context: Context) {
            if (running || !Prefs(context).agentPushes) return
            try {
                context.startForegroundService(Intent(context, AgentPushService::class.java))
            } catch (_: ForegroundServiceStartNotAllowedException) {
                // In the background without the battery exemption: HomeActivity retries.
            } catch (_: IllegalStateException) {
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AgentPushService::class.java))
        }

        fun batteryExempt(context: Context): Boolean =
            context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

        /** The system's "let Moss run in the background" dialog. */
        fun batteryIntent(context: Context): Intent =
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/** After a reboot or a Moss update: the listener comes back without opening home. */
class AgentPushBoot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> AgentPushService.start(context)
        }
    }
}
