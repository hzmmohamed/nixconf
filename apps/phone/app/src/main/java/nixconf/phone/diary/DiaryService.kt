package nixconf.phone.diary

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import nixconf.phone.AppServices
import nixconf.phone.R

/**
 * Foreground microphone service for one diary entry: starts the recording (off the main
 * thread - [DeviceKeys] may still be generating a key on first use) as soon as it has
 * while-in-use mic access, shows a fixed-text notification with Stop, and stops itself once
 * the recording leaves [RecState.Recording] (Saved or Failed). Started only from
 * [RecordActivity] while it is in the foreground - that is what gets it past Android 14's
 * background-start limit for microphone services (the failure [nixconf.phone.ime.KeepOnService]
 * already has to handle for the keyboard's own Keep On).
 */
class DiaryService : Service() {
    private lateinit var app: AppServices
    private var stateJob: Job? = null

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        app = AppServices.of(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.diary_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> app.diaryRecording.stop()
            else -> {
                startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                MicRoute.preferEarbuds(audioManager())
                app.scope.launch(Dispatchers.IO) { app.diaryRecording.start() }
            }
        }
        if (stateJob == null) stateJob = observeState()
        return START_NOT_STICKY
    }

    // Only Saved/Failed stop the service - the initial Idle value (seen the instant this
    // subscribes, before start() has had a chance to run on its own coroutine) must not.
    private fun observeState(): Job = app.scope.launch {
        app.diaryRecording.state.collect { state ->
            when (state) {
                is RecState.Recording -> getSystemService(NotificationManager::class.java).notify(ID, notification())
                is RecState.Saved, is RecState.Failed -> stopSelf()
                RecState.Idle -> Unit
            }
        }
    }

    override fun onDestroy() {
        stateJob?.cancel()
        MicRoute.release(audioManager())
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun audioManager() = getSystemService(AudioManager::class.java)

    private fun notification(): Notification {
        val stopIntent = Intent(this, DiaryService::class.java).setAction(ACTION_STOP)
        val pending = PendingIntent.getService(this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(getString(R.string.diary_recording_notification))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, getString(R.string.diary_stop_action), pending).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "diary_recording"
        private const val ID = 2
        const val ACTION_STOP = "nixconf.phone.diary.STOP"
    }
}
