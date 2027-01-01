package nixconf.grove

import android.content.Context
import android.media.AudioManager
import androidx.compose.ui.graphics.ImageBitmap
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import nixconf.core.audio.Recorder
import nixconf.grove.sync.BrainSync

/**
 * What Grove's entry points share (one process, one instance): the device key, the entry
 * store, the recorder and the recording. RecordActivity, DiaryService, the tile and
 * DiaryActivity all reach the same [recording] through [of], so a recording started from the
 * tile is the one the activity shows. Everything runs on [scope] (main thread, lives as long
 * as the process).
 *
 * Local-first: capture and reading never touch the network. [sync] sends sealed entries to
 * diary-brain over the tailnet once paired (Settings → Sync) and brings transcripts back; until
 * then it does nothing.
 */
/** The microphone a recording uses: the phone's own, or earbuds ([MicRoute.preferEarbuds]). */
enum class MicInput { Phone, Earbuds }

/**
 * A paper reading that ended: [entryId] is the entry, [kept] false when nothing of it is left
 * (no photos, and the recording was cancelled).
 */
data class PaperRead(val entryId: String, val kept: Boolean)

class GroveServices private constructor(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val keys = DeviceKeys(context)
    private val diaryRoot = File(context.filesDir, "diary")

    // The brain joins the recipients once paired (protocol §5.1); publicRecipients() still
    // decides alone whether there is anything this phone can seal to (NoRecipients).
    val store: EntryStore = EntryStore(diaryRoot, { keys.publicRecipients() + sync.brainRecipients() }, System::currentTimeMillis, KeystoreResumeKeys(diaryRoot), openOaep = OAEP_DEVICE)

    /** Sync with diary-brain: off until paired. Transcripts are sealed to this phone's own keys only. */
    val sync = BrainSync(context, store, diaryRoot, ownRecipients = { keys.publicRecipients() })
    /** The names the user kept or dropped: sealed to this phone's own keys, never sent. */
    val names = NameStore(File(diaryRoot, "names.pdy"), { keys.publicRecipients() }, OAEP_DEVICE)

    val recorder = Recorder(audioManager = context.getSystemService(AudioManager::class.java))
    val recording = DiaryRecording(
        store = store,
        audio = recorder,
        encoder = ::pickEncoder,
        zone = { ZoneId.systemDefault().id },
        now = System::currentTimeMillis,
    )

    /**
     * Quiet mode (spec §3 goals 4-6): Grove's own DND rule while anything captures. The
     * recording is hooked up here (below); Write and the paper loop call [QuietMode.begin] /
     * [QuietMode.end] themselves.
     */
    val quiet = QuietMode(context)

    /** The words the wrap-up offers (D3). */
    val moodWords = MoodWords(context)

    /**
     * The typed entry Write most recently saved, still open for its wrap-up's meta update
     * (public keys only, like [DiaryRecording.lastSavedEntry]); kept here so the wrap-up
     * survives a rotation. Null after a process restart: the wrap-up then reports it couldn't save.
     */
    @Volatile var lastTyped: EntryStore.OpenEntry? = null

    /**
     * The paper loop's entry being read in (DiaryActivity's paper page), open for public-key
     * meta writes: its photos, the recording (through [RecTarget.Into]) and its written-on.
     * Kept here so RecordActivity's reading and the loop share one handle (one writer, like
     * [lastTyped]). Null after a process restart: the loop then can't date that entry, which
     * waits under "Needs a date".
     */
    @Volatile var paperEntry: EntryStore.OpenEntry? = null

    /**
     * The paper loop's photos being sealed into a new entry: kept here, not in the screen, so
     * the activity being recreated mid-seal (the camera's orientation lock lifting) finds the
     * result and moves on, instead of an empty camera and an orphaned entry.
     */
    val paperSeals = PaperSeals<ImageBitmap>()

    /** How the paper loop's last reading ended, set by RecordActivity, taken by the loop. */
    val paperRead = MutableStateFlow<PaperRead?>(null)

    /** Which microphone the recording in progress uses; set by [DiaryService], shown on the record screen. */
    val micInput = MutableStateFlow(MicInput.Phone)

    /**
     * A Resume or Stop of the paused entry didn't go through (L3: the foreground refused, the
     * device key locked, the mic wouldn't open): the record screen and the notification say so
     * instead of only a log line. Cleared by the next attempt and once nothing is paused.
     */
    val pausedRefused = MutableStateFlow(false)

    /** Who took the microphone, for a [PauseReason.MicTaken] pause: read when it paused ([micTaker]). */
    val micTaker = MutableStateFlow<MicTaker>(MicTaker.Unknown)

    private val audioManager = context.getSystemService(AudioManager::class.java)

    init {
        // RSA-3072 Keystore generation takes real time (seconds): done once here, off the main
        // thread, so the capture path (publicRecipients(), which can't choose its thread) and
        // status() usually find the device key already there.
        scope.launch(Dispatchers.IO) { keys.warmUp() }
        // Cheap (SharedPreferences + a couple of AlarmManager calls): re-arms the nudges on
        // every app start, same as BootReceiver does after a reboot or a zone/clock change -
        // rearm() (not a blind reschedule) so this never cancels an outstanding "Later" snooze
        // or skips today's nudge just because some other entry point (a tile, the widget)
        // happened to construct GroveServices first.
        scope.launch(Dispatchers.IO) { Nudges.rearm(context) }
        // A kill mid-recording (or while paused) left an entry with a resume key: it comes back
        // paused, not Interrupted (spec §3 goal 1). Found without the device key (file checks
        // only), here, before any entry point can begin() a new recording past it.
        recording.recoverPaused()
        // A Stop or Cancel from paused that failed (including one queued behind a failed resume).
        recording.onRefused = { pausedRefused.value = true }
        // Quiet mode's failsafe (spec §5), next to recoverPaused for the same reason: nothing is
        // live at this point (Idle or Paused), so a rule Grove still owns was left on by a kill.
        quiet.failsafe()
        // A crash kills the process and nothing restarts Grove to run that failsafe (DiaryService
        // is START_NOT_STICKY), so the crash itself lifts quiet before Android's handler runs.
        Thread.setDefaultUncaughtExceptionHandler(liftingQuietOnCrash(Thread.getDefaultUncaughtExceptionHandler(), quiet::liftOnCrash))
        // Spoken capture is quiet while the microphone is open: from Recording (start, resume)
        // until Paused, Saved, Discarded or Failed. On the transition only, as Recording
        // re-emits for every level update.
        scope.launch {
            recording.state.map { it is RecState.Recording }.distinctUntilChanged().collect {
                if (it) quiet.begin(CaptureKind.Spoken) else quiet.end(CaptureKind.Spoken)
            }
        }
        scope.launch {
            recording.state.collect { if (it is RecState.Saved || it is RecState.Discarded) entriesChanged() }
        }
        // The paused entry's ongoing notification (spec §3 goal 2), from here rather than the
        // service, which leaves once paused: posted for a pause and for an entry found paused
        // at start, gone once it resumes, stops or is cancelled.
        scope.launch {
            recording.state.collect {
                if (it !is RecState.Paused) pausedRefused.value = false
                if (it is RecState.Paused && recording.pauseReason == PauseReason.MicTaken) micTaker.value = currentMicTaker()
            }
        }
        scope.launch {
            combine(recording.state, pausedRefused, micTaker) { state, refused, taker -> Triple(state, refused, taker) }.collect { (state, refused, taker) ->
                if (state is RecState.Paused) {
                    val needsKey = recording.pausedNeedsKey()
                    DiaryService.showPaused(context, state, needsKey, pausedBody(recording.pauseReason, needsKey, refused), taker, recording.pausedAt)
                } else {
                    DiaryService.cancelPaused(context)
                }
            }
        }
        // App start: transcripts that came in while closed, anything left unsent.
        scope.launch(Dispatchers.IO) {
            sync.refresh()
            sync.kickNow()
        }
    }

    // Android names no other app's recording to ordinary apps (a recording's client package is
    // system-only), so this is a call (the audio mode says so, no permission) or "another app".
    private fun currentMicTaker(): MicTaker {
        val mode = audioManager.mode
        return micTaker(appLabel = null, inCall = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION)
    }

    /**
     * The wrap-up's Discard (D4): deletes the entry just saved, if it is short and has never
     * left this phone. True if it went. Storage I/O: call it off the main thread.
     */
    fun discardLast(): Boolean = recording.discardLast(sync::uploaded).also { if (it) entriesChanged() }

    /**
     * Delete everywhere, after the Entry screen hid [id] here: in the background, as it may wait
     * for a sync pass to end ([BrainSync.deleteEverywhere]).
     */
    fun deleteEverywhere(id: String) {
        scope.launch(Dispatchers.IO) {
            try {
                sync.deleteEverywhere(id)
            } catch (e: Exception) {
                DiaryLog.w("delete everywhere failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Unhide of an entry [BrainSync.deletePending] for: withdraws the delete request on the next pass. */
    fun keepEntry(id: String) {
        scope.launch(Dispatchers.IO) {
            try {
                sync.requestPurge(id, false)
            } catch (e: Exception) {
                DiaryLog.w("keep entry failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Tells [sync] the sealed entries may have changed (a recording or a typed entry saved; app start). */
    fun entriesChanged() {
        scope.launch(Dispatchers.IO) { sync.entriesChanged(store) }
    }

    companion object {
        @Volatile private var instance: GroveServices? = null

        fun of(context: Context): GroveServices = instance ?: synchronized(this) {
            instance ?: GroveServices(context.applicationContext).also { instance = it }
        }

        /** The instance if this process already made one; null means nothing can be recording. */
        fun ifRunning(): GroveServices? = instance
    }
}
