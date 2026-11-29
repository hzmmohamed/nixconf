package nixconf.grove

import android.content.Context
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import nixconf.core.audio.Recorder
import nixconf.grove.sync.Sync

/**
 * What Grove's entry points share (one process, one instance): the device key, the entry
 * store, the recorder and the recording. RecordActivity, DiaryService, the tile and
 * DiaryActivity all reach the same [recording] through [of], so a recording started from the
 * tile is the one the activity shows. Everything runs on [scope] (main thread, lives as long
 * as the process).
 *
 * Local-first: nothing here talks to a network (the app has no INTERNET permission). [sync]
 * is the seam a later upload (to peacelily over Tailscale) plugs into; today it is
 * [Sync.Offline].
 */
class GroveServices private constructor(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val keys = DeviceKeys(context)
    val store = EntryStore(File(context.filesDir, "diary"), { keys.publicRecipients() }, System::currentTimeMillis, openOaep = OAEP_DEVICE)
    val recorder = Recorder()
    val recording = DiaryRecording(
        store = store,
        audio = recorder,
        encoder = ::pickEncoder,
        zone = { ZoneId.systemDefault().id },
        now = System::currentTimeMillis,
    )

    /** Where sealed entries go besides this phone: nowhere yet. */
    val sync: Sync = Sync.Offline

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
        scope.launch {
            recording.state.collect { if (it is RecState.Saved) entriesChanged() }
        }
        entriesChanged()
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
    }
}
