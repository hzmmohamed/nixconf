package nixconf.grove

import android.Manifest
import android.app.DatePickerDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.grove.ui.MoodPicker
import nixconf.grove.ui.toMood
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.PaperButton
import nixconf.core.ui.RecordButton
import nixconf.core.ui.RecordState
import nixconf.core.ui.Sizes
import nixconf.grove.ui.GroveFormat
import nixconf.grove.ui.enablePaperEdgeToEdge

// Stage's data classes hold only strings, but aren't Parcelable/Serializable, so they can't go
// into rememberSaveable directly (round 3 fix: before this, stage was a plain remember(), which
// doesn't survive a configuration-change recreation at all - rotating mid-Mood/About reset the
// visible step back to Recording even though the recording itself, and DiaryRecording's own
// state, were untouched). Encoded instead as two plain, directly-saveable primitives - a kind
// tag plus the one nullable string payload each variant needs (Recording has none) - the same
// pattern already used for seenEntryId, rather than a custom Saver for the sealed type itself.
private const val STAGE_KIND_RECORDING = "recording"
private const val STAGE_KIND_MOOD = "mood"
private const val STAGE_KIND_ABOUT = "about"
private const val STAGE_KIND_ERROR = "error"

private fun Stage.encode(): Pair<String, String?> = when (this) {
    Stage.Recording -> STAGE_KIND_RECORDING to null
    is Stage.Mood -> STAGE_KIND_MOOD to entryId
    is Stage.About -> STAGE_KIND_ABOUT to entryId
    is Stage.Error -> STAGE_KIND_ERROR to message
}

private fun decodeStage(kind: String, payload: String?): Stage = when (kind) {
    STAGE_KIND_MOOD -> Stage.Mood(payload!!)
    STAGE_KIND_ABOUT -> Stage.About(payload!!)
    STAGE_KIND_ERROR -> Stage.Error(payload!!)
    else -> Stage.Recording
}

/**
 * Every diary entry point (tile, widget, lock-screen nudge) opens this: shows while locked
 * ([setShowWhenLocked]/[setTurnScreenOn]), claims the attempt with [DiaryRecording.begin]
 * and starts [DiaryService] (a microphone foreground service - only while this activity is
 * itself in the foreground, which is what gets a mic service started on Android 14+), and
 * walks Stop -> mood tap -> "about when?" without ever needing the private key
 * (constraints.md: capture never depends on unlock). Not in recents (manifest
 * `excludeFromRecents`).
 *
 * `singleTask` means a second tap (tile/widget) while this activity is already alive is
 * delivered to [onNewIntent], not a fresh [onCreate] - [launchToken] is bumped there so the
 * Compose side treats it as a new launch (a fresh claim, a fresh [Stage]/[Seen]) without
 * recreating the Activity itself.
 */
class RecordActivity : ComponentActivity() {
    private lateinit var app: GroveServices
    private var micGranted by mutableStateOf(false)
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { micGranted = it }
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** Bumped by [onNewIntent]; read by [Screen] to key its per-launch state (claim, stage, seen). */
    private var launchToken by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enablePaperEdgeToEdge()
        super.onCreate(savedInstanceState)
        // No screenshots, and a blank Recents thumbnail: this screen is shown over the lock
        // screen and its mood/date step is the entry's own metadata.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        app = GroveServices.of(this)
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // Asked once, here: on the lock screen the system dialog may not actually show (it
        // needs the device unlocked), in which case NeedsMicScreen's own button is the retry
        // that works once it is. Repeating this on every onResume would otherwise nag.
        if (!micGranted) askMic.launch(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        dismissNudgeNotificationIfRecording(this.intent)
        // Paper behind the system bars, every stage inside them (and above the keyboard).
        setContent {
            GroveTheme {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) { Screen() }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dismissNudgeNotificationIfRecording(intent)
        launchToken++
    }

    // The daily nudge's notification is "Record"/body-tap launches this same Activity
    // (review #3) - starting a recording from it should clear it, same as it clears itself
    // when the user instead taps Later (Nudges.snooze).
    private fun dismissNudgeNotificationIfRecording(intent: Intent) {
        if (intent.getStringExtra(EXTRA_SOURCE) == SOURCE_NUDGE) Nudges.cancelNotification(this, Nudges.KIND_DAILY)
    }

    @Composable
    private fun Screen() {
        if (!micGranted) {
            NeedsMicScreen { askMic.launch(Manifest.permission.RECORD_AUDIO) }
            return
        }
        val recState by app.recording.state.collectAsState()
        val level by app.recorder.level.collectAsState()
        val launchId = launchToken
        val scope = rememberCoroutineScope()

        // All rememberSaveable, keyed on launchId: a genuinely new intent (onNewIntent bumps
        // launchId) must start a fresh claim/stage/seen - rememberSaveable's key only matters
        // for recomputation *within* a running composition (exactly like remember's), so a
        // changed key there means "recompute from the init lambda", same as claimed already
        // relies on. A configuration-change recreation is a *different* composition entirely:
        // there is no prior key to compare against, so the previously-saved value for this
        // slot is simply restored regardless of what launchId evaluates to this time - the
        // same mechanism that already made claimed survive rotation now also keeps stage/seen/
        // saveError (round 3 fix: these were plain remember()s, which don't survive a
        // recreation at all, resetting the visible step back to Recording on every rotation).
        var claimed by rememberSaveable(launchId) { mutableStateOf(false) }
        var stageKind by rememberSaveable(launchId) { mutableStateOf(STAGE_KIND_RECORDING) }
        var stagePayload by rememberSaveable(launchId) { mutableStateOf<String?>(null) }
        var seenStarted by rememberSaveable(launchId) { mutableStateOf(false) }
        var seenEntryId by rememberSaveable(launchId) { mutableStateOf<String?>(null) }
        var saveError by rememberSaveable(launchId) { mutableStateOf(false) }

        val stage = decodeStage(stageKind, stagePayload)
        fun setStage(s: Stage) {
            val (kind, payload) = s.encode()
            stageKind = kind
            stagePayload = payload
        }

        LaunchedEffect(launchId, recState) {
            if (!claimed) {
                claimed = true
                // begin() refusing means a recording is already under way (this is a second
                // tap landing on an already-live activity, not a fresh one) - RecordActivity
                // must not then also start a second service for it; the UI below still shows
                // whatever is actually happening, via the state read right after this call.
                if (app.recording.begin()) startForegroundService(Intent(this@RecordActivity, DiaryService::class.java))
            }
            // Always primed from the *current* value, not the recState captured above - begin()
            // may have just moved it synchronously (Idle/stale-terminal -> Starting), which the
            // snapshot taken before this effect started wouldn't reflect yet.
            val (nextS, nextSeen) = nextStage(stage, Seen(seenStarted, seenEntryId), app.recording.state.value)
            setStage(nextS)
            seenStarted = nextSeen.started
            seenEntryId = nextSeen.entryId
        }

        // attn chips (design §5.17)
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                if (saveError) {
                    Text(
                        stringResource(R.string.diary_save_failed),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                when (val s = stage) {
                    Stage.Recording -> RecordingScreen(recState, level) { stopRecording() }
                    is Stage.Mood -> MoodPicker(
                        onSkip = { setStage(Stage.About(s.entryId)) },
                        onSave = { choice ->
                            scope.launch {
                                saveError = !tryUpdateLast { it.copy(mood = choice.toMood()) }
                                setStage(Stage.About(s.entryId))
                            }
                        },
                    )
                    is Stage.About -> AboutScreen { about ->
                        scope.launch {
                            // Finishing right away would hide a failure: stay on this step
                            // with the "couldn't save" line above it instead (tap again to
                            // retry, Back to leave - the recording itself is kept either way).
                            if (tryUpdateLast { it.copy(about = about) }) finish() else saveError = true
                        }
                    }
                    is Stage.Error -> ErrorScreen(s.message) { finish() }
                }
            }
        }
    }

    // Never lets a failed reseal (storage full, a key problem) crash the activity or block
    // the mood/about flow - the recording itself is already saved; only this last bit of
    // metadata would be missing. True on success; false too when nothing was applied (the
    // process died between Stop and this tap, so there is no last entry any more) - shown
    // with the same "couldn't save" copy rather than pretending it saved.
    private suspend fun tryUpdateLast(f: (Entry) -> Entry): Boolean = try {
        withContext(Dispatchers.IO) { app.recording.updateLast(f) }.also { applied ->
            if (!applied) DiaryLog.w("updateLast: no entry to update")
        }
    } catch (e: Exception) {
        DiaryLog.w("updateLast failed: ${e.javaClass.simpleName}")
        false
    }

    private fun stopRecording() {
        startService(Intent(this, DiaryService::class.java).setAction(DiaryService.ACTION_STOP))
    }

    @Composable
    private fun NeedsMicScreen(onAllow: () -> Unit) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.diary_needs_mic_message), style = MaterialTheme.typography.titleMedium)
                InkButton(stringResource(R.string.diary_needs_mic_button), onClick = onAllow)
            }
        }
    }

    @Composable
    private fun RecordingScreen(recState: RecState, level: Float, onStop: () -> Unit) {
        val startedAt = (recState as? RecState.Recording)?.startedAt
        var elapsedMs by remember { mutableStateOf(0L) }
        LaunchedEffect(startedAt) {
            while (startedAt != null) {
                elapsedMs = System.currentTimeMillis() - startedAt
                delay(1000)
            }
        }
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                if (startedAt != null) GroveFormat.duration(elapsedMs) else stringResource(R.string.diary_starting),
                style = MaterialTheme.typography.displayMedium,
            )
            LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth())
            RecordButton(
                state = if (startedAt != null) RecordState.Recording else RecordState.Starting,
                onClick = onStop,
                label = stringResource(R.string.diary_stop),
                size = Sizes.stop,
                stateLabel = if (startedAt == null) stringResource(R.string.diary_starting) else null,
            )
        }
    }

    @Composable
    private fun AboutScreen(onDone: (About?) -> Unit) {
        val context = LocalContext.current
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.diary_about_title), style = MaterialTheme.typography.titleMedium)
            InkButton(stringResource(R.string.diary_about_now), onClick = { onDone(null) }, modifier = Modifier.fillMaxWidth())
            PaperButton(
                stringResource(R.string.diary_about_today),
                onClick = { onDone(About.Day(LocalDate.now().toString())) },
                modifier = Modifier.fillMaxWidth(),
            )
            PaperButton(
                stringResource(R.string.diary_about_yesterday),
                onClick = { onDone(About.Day(LocalDate.now().minusDays(1).toString())) },
                modifier = Modifier.fillMaxWidth(),
            )
            PaperButton(
                stringResource(R.string.diary_about_pick_date),
                onClick = { pickDate(context) { date -> onDone(About.Day(date.toString())) } },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    private fun pickDate(context: Context, onPicked: (LocalDate) -> Unit) {
        val today = LocalDate.now()
        DatePickerDialog(
            context,
            { _, year, month, day -> onPicked(LocalDate.of(year, month + 1, day)) },
            today.year,
            today.monthValue - 1,
            today.dayOfMonth,
        ).show()
    }

    @Composable
    private fun ErrorScreen(message: String, onClose: () -> Unit) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(message, style = MaterialTheme.typography.titleMedium)
            InkButton(stringResource(R.string.diary_error_close), onClick = onClose)
        }
    }

    companion object {
        const val ACTION_RECORD = "nixconf.grove.RECORD"
        const val EXTRA_SOURCE = "source"
        const val SOURCE_TILE = "tile"
        const val SOURCE_WIDGET = "widget"
        const val SOURCE_NUDGE = "nudge"
        const val SOURCE_APP = "app"

        // One PendingIntent request code per source, and the source in the Intent's data URI
        // too (not just the extra, which doesn't factor into Intent/PendingIntent identity) -
        // otherwise two sources sharing a request code and an otherwise-identical Intent
        // collide, and whichever PendingIntent was created first "wins" for every source after
        // it (the tile's and the widget's used to both resolve to request code 0).
        private const val REQUEST_CODE_TILE = 1
        private const val REQUEST_CODE_WIDGET = 2
        private const val REQUEST_CODE_NUDGE = 3
        private const val REQUEST_CODE_APP = 4

        private fun requestCodeFor(source: String) = when (source) {
            SOURCE_TILE -> REQUEST_CODE_TILE
            SOURCE_WIDGET -> REQUEST_CODE_WIDGET
            SOURCE_NUDGE -> REQUEST_CODE_NUDGE
            else -> REQUEST_CODE_APP
        }

        fun intentFor(context: Context, source: String): Intent =
            Intent(ACTION_RECORD, Uri.parse("grove://record?source=$source"), context, RecordActivity::class.java)
                .putExtra(EXTRA_SOURCE, source)

        /**
         * A [PendingIntent] that opens [RecordActivity] for [source] - its own request code and
         * its own Intent data, so the tile's, the widget's and (Task 9) a nudge's PendingIntents
         * never collide. Used directly by the tile (API 34+'s `startActivityAndCollapse`) and
         * the widget (`RemoteViews.setOnClickPendingIntent`).
         */
        fun recordIntent(context: Context, source: String): PendingIntent =
            PendingIntent.getActivity(context, requestCodeFor(source), intentFor(context, source), PendingIntent.FLAG_IMMUTABLE)
    }
}
