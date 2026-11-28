package nixconf.phone.diary

import android.Manifest
import android.app.DatePickerDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import nixconf.phone.AppServices
import nixconf.phone.R
import nixconf.phone.diary.ui.MoodPicker
import nixconf.phone.diary.ui.toMood
import nixconf.phone.ui.NixconfTheme

// What drives the screen after Stop: recState (RecState.Saved) only ever moves this stage
// forward once (see Screen's LaunchedEffect(recState)); Mood/About never come from recState
// itself, which stays Saved - they are local UI progress through the two-step wrap-up.
private sealed interface UiStage {
    data object Recording : UiStage
    data class Mood(val entryId: String) : UiStage
    data class About(val entryId: String) : UiStage
    data class Error(val message: String) : UiStage
}

/**
 * Every diary entry point (tile, widget, lock-screen nudge) opens this: shows while locked
 * ([setShowWhenLocked]/[setTurnScreenOn]), claims the attempt with [DiaryRecording.begin]
 * and starts [DiaryService] (a microphone foreground service - only while this activity is
 * itself in the foreground, which is what gets a mic service started on Android 14+), and
 * walks Stop -> mood tap -> "about when?" without ever needing the private key
 * (constraints.md: capture never depends on unlock). Not in recents (manifest
 * `excludeFromRecents`).
 */
class RecordActivity : ComponentActivity() {
    private lateinit var app: AppServices
    private var micGranted by mutableStateOf(false)
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { micGranted = it }
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        app = AppServices.of(this)
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // Asked once, here: on the lock screen the system dialog may not actually show (it
        // needs the device unlocked), in which case NeedsMicScreen's own button is the retry
        // that works once it is. Repeating this on every onResume would otherwise nag.
        if (!micGranted) askMic.launch(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { NixconfTheme { Screen() } }
    }

    override fun onResume() {
        super.onResume()
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    @Composable
    private fun Screen() {
        if (!micGranted) {
            NeedsMicScreen { askMic.launch(Manifest.permission.RECORD_AUDIO) }
            return
        }
        val recState by app.diaryRecording.state.collectAsState()
        val level by app.diaryRecorder.level.collectAsState()
        var stage by remember { mutableStateOf<UiStage>(UiStage.Recording) }
        var saveError by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()

        // rememberSaveable, not remember: a configuration change (rotation) recreates this
        // composition from scratch, which would otherwise re-run this effect and call begin()
        // (and start the service) a second time for the *same* launch. begin()'s own atomic
        // refusal is the backstop if this flag is ever lost (e.g. a process-death restart).
        var claimed by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            if (!claimed) {
                claimed = true
                if (app.diaryRecording.begin()) startForegroundService(Intent(this@RecordActivity, DiaryService::class.java))
            }
        }
        LaunchedEffect(recState) {
            when (val s = recState) {
                is RecState.Saved -> if (stage is UiStage.Recording) stage = UiStage.Mood(s.entryId)
                is RecState.Failed -> stage = UiStage.Error(s.message)
                else -> Unit
            }
        }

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
                    UiStage.Recording -> RecordingScreen(recState, level) { stopRecording() }
                    is UiStage.Mood -> MoodPicker(
                        onSkip = { stage = UiStage.About(s.entryId) },
                        onSave = { choice ->
                            scope.launch {
                                saveError = !tryUpdateLast { it.copy(mood = choice.toMood()) }
                                stage = UiStage.About(s.entryId)
                            }
                        },
                    )
                    is UiStage.About -> AboutScreen { about ->
                        scope.launch {
                            saveError = saveError || !tryUpdateLast { it.copy(about = about) }
                            finish()
                        }
                    }
                    is UiStage.Error -> ErrorScreen(s.message) { finish() }
                }
            }
        }
    }

    // Never lets a failed reseal (storage full, a key problem) crash the activity or block
    // the mood/about flow - the recording itself is already saved; only this last bit of
    // metadata would be missing. True on success.
    private suspend fun tryUpdateLast(f: (Entry) -> Entry): Boolean = try {
        withContext(Dispatchers.IO) { app.diaryRecording.updateLast(f) }
        true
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
                Button(onClick = onAllow) { Text(stringResource(R.string.diary_needs_mic_button)) }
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
                if (startedAt != null) formatElapsed(elapsedMs) else stringResource(R.string.diary_starting),
                style = MaterialTheme.typography.displayMedium,
            )
            LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth())
            Button(onClick = onStop, enabled = startedAt != null) { Text(stringResource(R.string.diary_stop)) }
        }
    }

    @Composable
    private fun AboutScreen(onDone: (About?) -> Unit) {
        val context = LocalContext.current
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.diary_about_title), style = MaterialTheme.typography.titleMedium)
            Button(onClick = { onDone(null) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.diary_about_now))
            }
            OutlinedButton(onClick = { onDone(About.Day(LocalDate.now().toString())) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.diary_about_today))
            }
            OutlinedButton(
                onClick = { onDone(About.Day(LocalDate.now().minusDays(1).toString())) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.diary_about_yesterday)) }
            OutlinedButton(onClick = { pickDate(context) { date -> onDone(About.Day(date.toString())) } }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.diary_about_pick_date))
            }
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
            Button(onClick = onClose) { Text(stringResource(R.string.diary_error_close)) }
        }
    }

    private fun formatElapsed(ms: Long): String {
        val totalSeconds = ms / 1000
        return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
    }

    companion object {
        const val ACTION_RECORD = "nixconf.phone.diary.RECORD"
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
            Intent(ACTION_RECORD, Uri.parse("pollen://diary/record?source=$source"), context, RecordActivity::class.java)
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
