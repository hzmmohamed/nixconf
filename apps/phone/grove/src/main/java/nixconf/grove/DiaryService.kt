package nixconf.grove

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.audio.MicRoute
import nixconf.grove.ui.GroveFormat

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
 * (the failure Pollen's KeepOnService already has to handle for the keyboard's own Keep
 * On) - but eligibility can still be lost between the activity starting this
 * service and [startForeground] actually running, so that call is guarded the same way.
 *
 * Pause and resume (spec §3): [ACTION_PAUSE] pauses; once [RecState.Paused] the service leaves
 * the foreground and ends, so the microphone foreground type goes with it (spec §6: the paused
 * entry survives the process dying through its resume key, not through this service). The
 * paused entry's ongoing notification is posted by [GroveServices] ([showPaused]), so it is
 * there after a kill too. [ACTION_RESUME] (the paused notification's Resume, the record
 * screen) comes back into the foreground with the microphone and resumes.
 */
class DiaryService : Service() {
    private lateinit var app: GroveServices
    private var stateJob: Job? = null

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        app = GroveServices.of(this)
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_CANCEL -> {
                val current = app.recording.state.value
                val cancel = intent.action == ACTION_CANCEL
                if (current is RecState.Starting || current is RecState.Recording) {
                    // The recorder thread's own stop()/join()/fsync/RSA meta rewrite: never on
                    // the main thread (ANR risk) - the state flow (observed below) drives the
                    // UI and the eventual stopSelf(), not this call returning.
                    app.scope.launch(Dispatchers.IO) { if (cancel) app.recording.cancel() else app.recording.stop() }
                } else if (current is RecState.Paused) {
                    // From paused (no microphone, nothing in the foreground): finished or
                    // discarded without reopening the audio. An entry another process paused
                    // needs the private key, which only works unlocked; failing that it stays
                    // paused (its notification then opens the app instead, see showPaused).
                    app.pausedRefused.value = false
                    app.scope.launch(Dispatchers.IO) {
                        val key = keyIfNeeded()
                        if (cancel) app.recording.cancel(key) else app.recording.stop(key)
                        withContext(Dispatchers.Main) {
                            // Still paused: it didn't go through (L3). Said on the record screen
                            // and in the notification, whose actions then open Grove.
                            if (app.recording.state.value is RecState.Paused) app.pausedRefused.value = true
                            if (!sawStarting) stopSelf(startId)
                        }
                    }
                } else {
                    // Nothing running for this (or any) attempt - a stray/duplicate Stop (e.g.
                    // a notification tapped after the recording already ended) - sawStarting
                    // will never flip for an instance that never actually started anything, so
                    // this is the only way it would ever stop. Nothing else to do.
                    stopSelf()
                }
            }
            ACTION_PAUSE -> {
                if (app.recording.state.value is RecState.Recording) {
                    // Drain, seal and reseal meta: off the main thread, like a stop. The Paused
                    // that follows takes the service out of the foreground (observeState).
                    app.scope.launch(Dispatchers.IO) { app.recording.pause(PauseReason.User) }
                } else if (!sawStarting) {
                    stopSelf(startId)
                }
            }
            ACTION_RESUME -> {
                // Started with startForegroundService (the notification's Resume, the record
                // screen): into the foreground first, whatever happens next. Refused (no
                // while-in-use mic access from where it was tapped): said, and the paused
                // notification's Resume then opens the record screen instead (L3).
                app.pausedRefused.value = false
                if (!enterForeground()) {
                    if (app.recording.state.value is RecState.Paused) app.pausedRefused.value = true
                    return START_NOT_STICKY
                }
                val paused = app.recording.state.value as? RecState.Paused
                val id = intent.getStringExtra(EXTRA_ENTRY_ID) ?: paused?.entryId
                if (paused == null || paused.entryId != id) {
                    if (!sawStarting) leave()
                    return START_NOT_STICKY
                }
                sawStarting = true
                resuming = true
                routeMic()
                app.scope.launch(Dispatchers.IO) {
                    val ok = app.recording.resume(paused.entryId, keyIfNeeded())
                    withContext(Dispatchers.Main) {
                        resuming = false
                        // Still paused (a key needed and locked, the codec changed, the mic
                        // wouldn't open): out of the foreground again, the paused notification
                        // stays and says so.
                        if (!ok && app.recording.state.value is RecState.Paused) {
                            app.pausedRefused.value = true
                            leave()
                        }
                    }
                }
            }
            else -> {
                if (!enterForeground()) {
                    // No while-in-use mic access any more (e.g. the activity lost the
                    // foreground between starting this service and this call running):
                    // report it through the same state RecordActivity already watches,
                    // rather than crash.
                    app.recording.failToStart(getString(R.string.diary_could_not_start_background))
                    return START_NOT_STICKY
                }
                // Set synchronously here, not left for observeState()'s collector to discover:
                // RecordActivity's begin() already moved the shared state to Starting before
                // this service was even started, but StateFlow conflation could still let a
                // *fresh* collector's very first delivery land directly on Recording (skipping
                // Starting) if it is slow to subscribe - sawStarting must not depend on ever
                // actually seeing a Starting emission.
                sawStarting = true
                routeMic()
                app.scope.launch(Dispatchers.IO) { app.recording.start() }
            }
        }
        if (stateJob == null) stateJob = observeState()
        return START_NOT_STICKY
    }

    // startForeground with the microphone type; false (and the service stopped) when Android
    // refuses it (no while-in-use mic access from where this was started).
    private fun enterForeground(): Boolean = try {
        startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        true
    } catch (e: Exception) {
        DiaryLog.w("foreground refused: ${e.javaClass.simpleName}")
        stopSelf()
        false
    }

    private fun routeMic() {
        val earbuds = MicRoute.preferEarbuds(audioManager(), DiaryLog::i)
        app.micInput.value = if (earbuds) MicInput.Earbuds else MicInput.Phone
        app.recorder.source = if (earbuds) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        DiaryLog.i("mic source: ${if (earbuds) "VOICE_COMMUNICATION (earbuds)" else "VOICE_RECOGNITION"}")
    }

    // The device key for a paused entry another process paused, if it can be had (it is only
    // usable unlocked; a locked one fails where it is used, leaving the entry paused).
    private fun keyIfNeeded() = if (app.recording.pausedNeedsKey()) runCatching { app.keys.privateKey() }.getOrNull() else null

    // Out of the foreground (the microphone type goes) and ended.
    private fun leave() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Set while this instance's [ACTION_RESUME] runs: the Paused it starts from is not a pause. */
    private var resuming = false

    // Guards against a *stale* Saved/Failed - left in the shared state by a previous entry -
    // being present the instant a fresh instance subscribes, before this instance's own
    // start() has run at all. Set synchronously in onStartCommand's start path (see above);
    // also set defensively on Recording here, in case anything ever starts a recording for
    // this service without going through that path first.
    private var sawStarting = false

    private fun observeState(): Job = app.scope.launch {
        app.recording.state.collect { state ->
            when (state) {
                RecState.Starting -> sawStarting = true
                is RecState.Recording -> {
                    sawStarting = true
                    getSystemService(NotificationManager::class.java).notify(ID, notification(state.startedAt))
                }
                is RecState.Saved, is RecState.Discarded, is RecState.Failed -> if (sawStarting) stopSelf()
                // Paused: the microphone is released, so is the foreground (and its mic type).
                is RecState.Paused -> if (sawStarting && !resuming) leave()
                RecState.Idle -> Unit
            }
            // The widget shows Stop and a running clock while recording, Record otherwise.
            RecordWidget.update(this@DiaryService, state)
        }
    }

    override fun onDestroy() {
        stateJob?.cancel()
        // Teardown ends quiet too (spec §5), in case the state never left Recording.
        app.quiet.end(CaptureKind.Spoken)
        MicRoute.release(audioManager())
        app.micInput.value = MicInput.Phone
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun audioManager() = getSystemService(AudioManager::class.java)

    // Fixed, content-free copy. While recording, the time since [startedAt] runs as a
    // chronometer; the small icon sits on `error` (recording); a tap opens the record screen
    // and Stop stops. Before the microphone is open there is no start time yet (no clock).
    private fun notification(startedAt: Long? = null): Notification {
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setColor(getColor(nixconf.core.R.color.paper_error))
            .setContentTitle(getString(R.string.diary_recording_notification))
            .setContentIntent(RecordActivity.recordIntent(this, RecordActivity.SOURCE_NOTIFICATION))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, nixconf.core.R.drawable.ic_pause),
                    getString(R.string.diary_pause_action),
                    PendingIntent.getService(this, REQUEST_PAUSE, Intent(this, DiaryService::class.java).setAction(ACTION_PAUSE), PendingIntent.FLAG_IMMUTABLE),
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, nixconf.core.R.drawable.ic_stop),
                    getString(R.string.diary_stop_action),
                    stopIntent(this),
                ).build(),
            )
        if (startedAt != null) builder.setWhen(startedAt).setShowWhen(true).setUsesChronometer(true)
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "diary_recording"
        private const val ID = 2

        /** The paused entry's notification: its own id, as it outlives this service. */
        private const val PAUSED_ID = 3
        private const val REQUEST_PAUSE = 1
        private const val REQUEST_RESUME = 2
        const val ACTION_STOP = "nixconf.grove.STOP"
        const val ACTION_CANCEL = "nixconf.grove.CANCEL"
        const val ACTION_PAUSE = "nixconf.grove.PAUSE"
        const val ACTION_RESUME = "nixconf.grove.RESUME"

        /** [ACTION_RESUME]'s entry: resumed only if it is still the paused one. */
        const val EXTRA_ENTRY_ID = "nixconf.grove.ENTRY_ID"

        private fun ensureChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.diary_channel_name), NotificationManager.IMPORTANCE_LOW),
            )
        }

        /** Resumes [entryId] (the record screen's Resume): a foreground service start, so only from the foreground or a notification. */
        fun resumeIntent(context: Context, entryId: String): Intent =
            Intent(context, DiaryService::class.java).setAction(ACTION_RESUME).putExtra(EXTRA_ENTRY_ID, entryId)

        /**
         * The paused entry's ongoing notification, "Diary paused · m:ss" (no length when not
         * known yet) with Resume and Stop, and a line for why ([body]: "Paused at 21:44", who
         * took the microphone, "Grove was closed…", or that a Resume/Stop didn't go through).
         * When the entry needs the device key (paused by another process:
         * [DiaryRecording.pausedNeedsKey]) or the last try was refused, both open the record
         * screen, which asks for the unlock and does that action ([RecordActivity.pausedActionIntent]),
         * instead of failing quietly in the background.
         *
         * Android 14+ lets the user swipe even an ongoing notification away; Home's paused row
         * stays, and the next state change (or Grove start) posts it again.
         */
        fun showPaused(context: Context, state: RecState.Paused, needsKey: Boolean, body: PausedBody, taker: MicTaker, pausedAt: Long?) {
            ensureChannel(context)
            val title = if (state.durationMs > 0 && !needsKey) {
                context.getString(R.string.diary_paused_notification, GroveFormat.duration(state.durationMs))
            } else {
                context.getString(R.string.diary_paused_notification_untimed)
            }
            val text = when (body) {
                PausedBody.You -> pausedAt?.let {
                    val t = java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
                    context.getString(R.string.diary_paused_notification_you, GroveFormat.time(t, GroveFormat.is24Hour(context), context.resources.configuration.locales[0]))
                }
                PausedBody.MicTaken -> when (taker) {
                    is MicTaker.App -> context.getString(R.string.diary_paused_notification_mic_app, taker.name)
                    MicTaker.Call -> context.getString(R.string.diary_paused_notification_mic_call)
                    MicTaker.Unknown -> context.getString(R.string.diary_paused_notification_mic_unknown)
                }
                PausedBody.Closed -> context.getString(R.string.diary_paused_notification_closed)
                PausedBody.Refused -> context.getString(R.string.diary_paused_notification_refused)
            }
            val open = RecordActivity.recordIntent(context, RecordActivity.SOURCE_NOTIFICATION)
            val viaApp = needsKey || body == PausedBody.Refused
            val resume = if (viaApp) {
                RecordActivity.pausedActionIntent(context, PausedAction.Resume)
            } else {
                PendingIntent.getForegroundService(context, REQUEST_RESUME, resumeIntent(context, state.entryId), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val stop = if (viaApp) RecordActivity.pausedActionIntent(context, PausedAction.Stop) else stopIntent(context)
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_mic)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .addAction(Notification.Action.Builder(Icon.createWithResource(context, nixconf.core.R.drawable.ic_play_arrow), context.getString(R.string.diary_resume_action), resume).build())
                .addAction(Notification.Action.Builder(Icon.createWithResource(context, nixconf.core.R.drawable.ic_stop), context.getString(R.string.diary_stop_action), stop).build())
                .build()
            context.getSystemService(NotificationManager::class.java).notify(PAUSED_ID, notification)
        }

        fun cancelPaused(context: Context) {
            context.getSystemService(NotificationManager::class.java).cancel(PAUSED_ID)
        }

        /** Stops the recording in progress: the notification's Stop and the widget's stop square. */
        fun stopIntent(context: Context): PendingIntent =
            PendingIntent.getService(context, 0, Intent(context, DiaryService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
    }
}
