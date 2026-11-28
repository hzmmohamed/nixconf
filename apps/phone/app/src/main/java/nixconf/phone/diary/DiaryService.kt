package nixconf.phone.diary

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import nixconf.phone.AppServices
import nixconf.phone.R

/**
 * Foreground microphone service for one diary entry: starts the recording (off the main
 * thread - [DeviceKeys] may still be generating a key on first use) as soon as it has
 * while-in-use mic access, shows a fixed-text notification with Stop, and stops itself once
 * the recording *this instance* started leaves [RecState.Recording] (Saved or Failed).
 * [RecordActivity] has already claimed the attempt with [DiaryRecording.begin] before
 * starting this service - that is what keeps [observeState] from mistaking a *stale*
 * terminal value, left over from a previous entry, for this one finishing before [start]
 * has even run (R26 fix). Started only while [RecordActivity] is itself in the foreground -
 * that is what gets it past Android 14's background-start limit for microphone services
 * (the failure [nixconf.phone.ime.KeepOnService] already has to handle for the keyboard's
 * own Keep On) - but eligibility can still be lost between the activity starting this
 * service and [startForeground] actually running, so that call is guarded the same way.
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
            ACTION_STOP -> {
                val current = app.diaryRecording.state.value
                if (current is RecState.Starting || current is RecState.Recording) {
                    // The recorder thread's own stop()/join()/fsync/RSA meta rewrite: never on
                    // the main thread (ANR risk) - the state flow (observed below) drives the
                    // UI and the eventual stopSelf(), not this call returning.
                    app.scope.launch(Dispatchers.IO) { app.diaryRecording.stop() }
                } else {
                    // Nothing running for this (or any) attempt - a stray/duplicate Stop (e.g.
                    // a notification tapped after the recording already ended) - sawStarting
                    // will never flip for an instance that never actually started anything, so
                    // this is the only way it would ever stop. Nothing else to do.
                    stopSelf()
                }
            }
            else -> {
                try {
                    startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                } catch (e: Exception) {
                    // No while-in-use mic access any more (e.g. the activity lost the
                    // foreground between starting this service and this call running):
                    // report it through the same state RecordActivity already watches,
                    // rather than crash.
                    app.diaryRecording.failToStart(getString(R.string.diary_could_not_start_background))
                    stopSelf()
                    return START_NOT_STICKY
                }
                // Set synchronously here, not left for observeState()'s collector to discover:
                // RecordActivity's begin() already moved the shared state to Starting before
                // this service was even started, but StateFlow conflation could still let a
                // *fresh* collector's very first delivery land directly on Recording (skipping
                // Starting) if it is slow to subscribe - sawStarting must not depend on ever
                // actually seeing a Starting emission.
                sawStarting = true
                val earbuds = MicRoute.preferEarbuds(audioManager())
                app.diaryRecorder.source = if (earbuds) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
                DiaryLog.i("mic source: ${if (earbuds) "VOICE_COMMUNICATION (earbuds)" else "VOICE_RECOGNITION"}")
                app.scope.launch(Dispatchers.IO) { app.diaryRecording.start() }
            }
        }
        if (stateJob == null) stateJob = observeState()
        return START_NOT_STICKY
    }

    // Guards against a *stale* Saved/Failed - left in the shared state by a previous entry -
    // being present the instant a fresh instance subscribes, before this instance's own
    // start() has run at all. Set synchronously in onStartCommand's start path (see above);
    // also set defensively on Recording here, in case anything ever starts a recording for
    // this service without going through that path first.
    private var sawStarting = false

    private fun observeState(): Job = app.scope.launch {
        app.diaryRecording.state.collect { state ->
            when (state) {
                RecState.Starting -> sawStarting = true
                is RecState.Recording -> {
                    sawStarting = true
                    getSystemService(NotificationManager::class.java).notify(ID, notification())
                }
                is RecState.Saved, is RecState.Failed -> if (sawStarting) stopSelf()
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
