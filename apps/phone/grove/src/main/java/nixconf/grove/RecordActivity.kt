package nixconf.grove

import android.Manifest
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.R as CoreR
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.DangerButton
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.InlineConfirm
import nixconf.core.ui.PaperButton
import nixconf.core.ui.PaperCircleButton
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.RecordButton
import nixconf.core.ui.RecordState
import nixconf.core.ui.Screen
import nixconf.core.ui.Sizes
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.Waveform
import nixconf.grove.ui.GroveFormat
import nixconf.grove.ui.MoodAndWords
import nixconf.grove.ui.SavedHeader
import nixconf.grove.ui.WrapUpSaver
import nixconf.grove.ui.enablePaperEdgeToEdge

/**
 * Every diary entry point (tile, widget, lock-screen nudge, the recording notification)
 * opens this: shows while locked ([setShowWhenLocked]/[setTurnScreenOn]), claims the attempt
 * with [DiaryRecording.begin] and starts [DiaryService] (a microphone foreground service -
 * only while this activity is itself in the foreground, which is what gets a mic service
 * started on Android 14+), and walks the record screen (Record B Tape) -> the wrap-up
 * (Wrap-up A) without ever needing the private key (constraints.md: capture never depends on
 * unlock). Not in recents (manifest `excludeFromRecents`). The only permission it asks for is
 * the microphone, and only when it is missing; the rest is asked from Home (first run).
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

    /** Bumped by [onNewIntent] and by "Try again"; read by [Root] to key its per-launch state (claim, stage, seen). */
    private var launchToken by mutableIntStateOf(0)

    /**
     * Writes the wrap-up's current choice, if it has anything new (set while the wrap-up shows).
     * [onStop] runs it, so Home or the screen going off keeps what was chosen, like Done.
     */
    private var flushWrapUp: (() -> Unit)? = null

    /**
     * Set when the paper loop (DiaryActivity) opened this to read a page aloud: the entry its
     * photos made, if any, and the step caption for the top line. A paper reading skips the
     * wrap-up: Stop reports to the loop ([GroveServices.paperRead]) and closes.
     */
    private var paper by mutableStateOf<PaperLaunch?>(null)

    private class PaperLaunch(val entryId: String?, val caption: String)

    private fun paperOf(intent: Intent): PaperLaunch? =
        if (intent.getStringExtra(EXTRA_SOURCE) != SOURCE_PAPER) {
            null
        } else {
            PaperLaunch(intent.getStringExtra(EXTRA_PAPER_ENTRY)?.ifEmpty { null }, intent.getStringExtra(EXTRA_PAPER_CAPTION).orEmpty())
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enablePaperEdgeToEdge()
        super.onCreate(savedInstanceState)
        // No screenshots, and a blank Recents thumbnail: this screen is shown over the lock
        // screen and its wrap-up is the entry's own metadata.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        app = GroveServices.of(this)
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // Asked once, here: on the lock screen the system dialog may not actually show (it
        // needs the device unlocked), in which case the needs-mic screen's own button is the
        // retry that works once it is. Repeating this on every onResume would otherwise nag.
        if (!micGranted) askMic.launch(Manifest.permission.RECORD_AUDIO)
        dismissNudgeNotificationIfRecording(this.intent)
        // Restored first: a paper mode kept across a notification tap isn't in the intent.
        paper = if (savedInstanceState?.containsKey(STATE_PAPER) == true) paperFrom(savedInstanceState) else paperOf(this.intent)
        setContent { GroveTheme { Root() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val p = paper
        outState.putBoolean(STATE_PAPER, p != null)
        if (p != null) {
            outState.putString(EXTRA_PAPER_ENTRY, p.entryId)
            outState.putString(EXTRA_PAPER_CAPTION, p.caption)
        }
    }

    private fun paperFrom(state: Bundle): PaperLaunch? =
        if (!state.getBoolean(STATE_PAPER)) null else PaperLaunch(state.getString(EXTRA_PAPER_ENTRY), state.getString(EXTRA_PAPER_CAPTION).orEmpty())

    override fun onResume() {
        super.onResume()
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    override fun onStop() {
        flushWrapUp?.invoke()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dismissNudgeNotificationIfRecording(intent)
        // The recording notification's tap during a paper reading keeps it one: its Stop still
        // goes back to the loop.
        val live = app.recording.state.value.let { it is RecState.Starting || it is RecState.Recording }
        paper = paperOf(intent) ?: paper.takeIf { live && intent.getStringExtra(EXTRA_SOURCE) == SOURCE_NOTIFICATION }
        launchToken++
    }

    // The daily nudge's notification is "Record"/body-tap launches this same Activity
    // (review #3) - starting a recording from it should clear it, same as it clears itself
    // when the user instead taps Later (Nudges.snooze).
    private fun dismissNudgeNotificationIfRecording(intent: Intent) {
        if (intent.getStringExtra(EXTRA_SOURCE) == SOURCE_NUDGE) Nudges.cancelNotification(this, Nudges.KIND_DAILY)
    }

    @Composable
    private fun Root() {
        if (!micGranted) {
            NeedsMicScreen(onAllow = { askMic.launch(Manifest.permission.RECORD_AUDIO) }, onClose = { finish() })
            return
        }
        val recState by app.recording.state.collectAsState()
        val launchId = launchToken

        // All rememberSaveable, keyed on launchId: a genuinely new intent (onNewIntent bumps
        // launchId) must start a fresh claim/stage/seen - rememberSaveable's key only matters
        // for recomputation *within* a running composition (exactly like remember's), so a
        // changed key there means "recompute from the init lambda". A configuration-change
        // recreation is a *different* composition entirely: there is no prior key to compare
        // against, so the previously-saved value for this slot is simply restored regardless
        // of what launchId evaluates to this time - which is what keeps the claim, the stage
        // and what this launch has seen across a rotation.
        var claimed by rememberSaveable(launchId) { mutableStateOf(false) }
        var stageKind by rememberSaveable(launchId) { mutableStateOf(Stage.Recording.encode().first) }
        var stagePayload by rememberSaveable(launchId) { mutableStateOf<String?>(null) }
        var seenStarted by rememberSaveable(launchId) { mutableStateOf(false) }
        var seenEntryId by rememberSaveable(launchId) { mutableStateOf<String?>(null) }

        val stage = decodeStage(stageKind, stagePayload)
        fun setStage(s: Stage) {
            val (kind, payload) = s.encode()
            stageKind = kind
            stagePayload = payload
        }

        val paperLaunch = paper
        LaunchedEffect(launchId, recState) {
            if (cancelledThisLaunch(Seen(seenStarted, seenEntryId), recState)) {
                val discarded = recState as RecState.Discarded
                if (paperLaunch != null) app.paperRead.value = PaperRead(discarded.entryId, discarded.kept)
                finish()
                return@LaunchedEffect
            }
            if (!claimed) {
                claimed = true
                // The paper loop's reading goes into the entry its photos made, or makes a new
                // paper entry; anything else records a spoken one.
                val target = when {
                    paperLaunch == null -> RecTarget.Spoken
                    else -> app.paperEntry?.takeIf { it.entry.id == paperLaunch.entryId }?.let { RecTarget.Into(it) } ?: RecTarget.NewPaper
                }
                // begin() refusing means a recording is already under way (this is a second
                // tap landing on an already-live activity, not a fresh one) - RecordActivity
                // must not then also start a second service for it; the UI below still shows
                // whatever is actually happening, via the state read right after this call.
                if (app.recording.begin(target)) startForegroundService(Intent(this@RecordActivity, DiaryService::class.java))
            }
            // Always primed from the *current* value, not the recState captured above - begin()
            // may have just moved it synchronously (Idle/stale-terminal -> Starting), which the
            // snapshot taken before this effect started wouldn't reflect yet.
            val (nextS, nextSeen) = nextStage(stage, Seen(seenStarted, seenEntryId), app.recording.state.value)
            setStage(nextS)
            seenStarted = nextSeen.started
            seenEntryId = nextSeen.entryId
        }

        // A paper reading that saved: back to the loop, which dates it (no mood step). Only for
        // a paper entry: a spoken recording already under way when the loop opened this keeps
        // its own wrap-up.
        val paperSaved = (stage as? Stage.WrapUp)?.takeIf { paperLaunch != null }?.let { wrap ->
            app.recording.lastSavedEntry()?.takeIf { it.entry.id == wrap.entryId && it.entry.kind == Kind.paper }
        }
        if (paperSaved != null) {
            LaunchedEffect(paperSaved) {
                app.paperEntry = paperSaved
                app.paperRead.value = PaperRead(paperSaved.entry.id, kept = true)
                finish()
            }
            Screen(scroll = false) {}
            return
        }

        when (stage) {
            Stage.Recording -> RecordingScreen(recState, paperLaunch?.caption, onStop = ::stopRecording, onMark = ::mark, onCancel = ::cancelRecording)
            is Stage.WrapUp -> WrapUpScreen(stage)
            is Stage.Error -> ErrorScreen(stage.reason, onRetry = { launchToken++ }, onClose = { finish() })
            is Stage.Paused -> PausedScreen(stage)
        }
    }

    // Into the foreground with the microphone again; the service resumes the entry.
    private fun resumePaused(entryId: String) {
        startForegroundService(DiaryService.resumeIntent(this, entryId))
    }

    /**
     * Placeholder until the paused screen's design (the Task 6 mockup): the paused entry's
     * actions only - Resume, Stop (save) and Cancel (asks first, deletes) - in existing parts.
     */
    @Composable
    private fun PausedScreen(stage: Stage.Paused) {
        var confirmCancel by rememberSaveable { mutableStateOf(false) }
        BackHandler(enabled = confirmCancel) { confirmCancel = false }
        Screen(scroll = false) {
            Column(
                Modifier.fillMaxWidth().padding(top = Space.xxxl, start = Space.gutter, end = Space.gutter),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Space.l),
            ) {
                Text(
                    if (stage.durationMs > 0) {
                        stringResource(R.string.diary_paused_notification, GroveFormat.duration(stage.durationMs))
                    } else {
                        stringResource(R.string.diary_paused_notification_untimed)
                    },
                    style = MaterialTheme.typography.titleLarge,
                )
                if (confirmCancel) {
                    InlineConfirm(
                        stringResource(R.string.diary_cancel_recording_title),
                        Modifier.fillMaxWidth().widthIn(max = 420.dp),
                        body = stringResource(R.string.diary_cancel_recording_body),
                        tone = Tone.Error,
                    ) {
                        PaperButton(stringResource(R.string.diary_keep_recording), onClick = { confirmCancel = false })
                        DangerButton(stringResource(R.string.diary_discard), onClick = {
                            confirmCancel = false
                            cancelRecording()
                        })
                    }
                } else {
                    PaperButton(stringResource(R.string.diary_resume_action), onClick = { resumePaused(stage.entryId) })
                    PaperButton(stringResource(R.string.diary_stop), onClick = ::stopRecording)
                    PaperButton(stringResource(R.string.diary_cancel_recording), onClick = { confirmCancel = true })
                }
            }
        }
    }

    private fun stopRecording() {
        startService(Intent(this, DiaryService::class.java).setAction(DiaryService.ACTION_STOP))
    }

    // Stops and deletes: the service runs it off the main thread, and the screen closes on
    // the Discarded that follows (see Root).
    private fun cancelRecording() {
        startService(Intent(this, DiaryService::class.java).setAction(DiaryService.ACTION_CANCEL))
    }

    // A meta reseal: off the main thread, on the process scope so leaving the screen right
    // after the tap doesn't cancel it.
    private fun mark() {
        app.scope.launch(Dispatchers.IO) { app.recording.mark() }
    }

    // Never lets a failed reseal (storage full, a key problem) crash the activity - the
    // recording itself is already saved; only this last bit of metadata would be missing.
    // True on success; false too when there is no [entry] to write to (the process died
    // between Stop and here) - shown with the same "couldn't save" copy rather than
    // pretending it saved.
    private suspend fun tryUpdate(entry: EntryStore.OpenEntry?, f: (Entry) -> Entry): Boolean {
        if (entry == null) {
            DiaryLog.w("wrap-up: no entry to update")
            return false
        }
        return try {
            withContext(Dispatchers.IO) { entry.update(f) }
            true
        } catch (e: Exception) {
            DiaryLog.w("wrap-up update failed: ${e.javaClass.simpleName}")
            false
        }
    }

    /** The record screen's top line: "Grove" (or the lock and "Phone locked") and the mic route. */
    @Composable
    private fun TopLine(locked: Boolean, input: MicInput?, stepCaption: String? = null) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s).heightIn(min = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val caption = MaterialTheme.typography.labelMedium
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (locked) Icon(painterResource(CoreR.drawable.ic_lock), contentDescription = null, tint = muted, modifier = Modifier.size(16.dp))
                Text(
                    if (locked) stringResource(R.string.diary_phone_locked) else stepCaption ?: stringResource(R.string.app_name),
                    style = caption,
                    color = muted,
                    maxLines = 1,
                )
            }
            if (input != null) RouteChip(input)
        }
    }

    /** Which microphone is live: a quiet chip (hairline, 32 high), not a control. */
    @Composable
    private fun RouteChip(input: MicInput) {
        val label = stringResource(if (input == MicInput.Earbuds) R.string.diary_mic_earbuds else R.string.diary_mic_phone)
        val description = stringResource(R.string.diary_mic_route, label)
        Row(
            Modifier
                .height(32.dp)
                .border(Border.hairline, GroveTheme.colors.hairline, RoundedCornerShape(Radius.control))
                .padding(start = 10.dp, end = 12.dp)
                .clearAndSetSemantics { contentDescription = description },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                painterResource(if (input == MicInput.Earbuds) CoreR.drawable.ic_headphones else CoreR.drawable.ic_smartphone),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }

    /**
     * Record B Tape: the top line, the timer (`display`, Latin digits) over the start date
     * and time, the rolling waveform (newest [LevelHistory.INK_BARS] in ink), and in the
     * bottom third the 96 dp Stop with the 56 dp Mark to its end and Cancel to its start (asks
     * first in place of the waveform, unless under [DISCARD_UNDER_MS], the same bar as the wrap-up's Discard). While starting: "Starting…",
     * "Getting the microphone", a flat line and a disabled Stop with a spinner.
     */
    @Composable
    private fun RecordingScreen(recState: RecState, paperCaption: String?, onStop: () -> Unit, onMark: () -> Unit, onCancel: () -> Unit) {
        val startedAt = (recState as? RecState.Recording)?.startedAt
        val starting = startedAt == null
        val keyguard = remember { getSystemService(KeyguardManager::class.java) }
        var locked by remember { mutableStateOf(keyguard.isKeyguardLocked) }
        var elapsedMs by remember { mutableLongStateOf(0L) }
        LaunchedEffect(startedAt) {
            while (true) {
                locked = keyguard.isKeyguardLocked
                if (startedAt == null) {
                    delay(1000)
                } else {
                    elapsedMs = System.currentTimeMillis() - startedAt
                    delay(1000 - elapsedMs.mod(1000L)) // tick on the second
                }
            }
        }
        var levels by remember { mutableStateOf(LevelHistory.empty) }
        LaunchedEffect(startedAt) {
            if (startedAt == null) return@LaunchedEffect
            levels = LevelHistory.empty
            var peak = 0f
            launch { app.recorder.level.collect { peak = maxOf(peak, it) } }
            while (true) {
                delay(LevelHistory.BUCKET_MS)
                levels = LevelHistory.push(levels, peak)
                peak = 0f
            }
        }
        val input by app.micInput.collectAsState()
        val context = LocalContext.current
        val locale = LocalConfiguration.current.locales[0]

        var confirmCancel by rememberSaveable { mutableStateOf(false) }
        BackHandler(enabled = confirmCancel) { confirmCancel = false }

        Screen(scroll = false) {
            TopLine(locked, input, paperCaption)
            Column(Modifier.fillMaxWidth().padding(top = Space.xxxl, start = Space.gutter, end = Space.gutter), horizontalAlignment = Alignment.CenterHorizontally) {
                if (starting) {
                    Text(
                        stringResource(R.string.diary_starting),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.height(56.dp).padding(top = 14.dp),
                    )
                    Caption(stringResource(R.string.diary_getting_mic))
                } else {
                    Text(GroveFormat.duration(elapsedMs), style = MaterialTheme.typography.displayMedium, maxLines = 1)
                    val at = Instant.ofEpochMilli(startedAt!!).atZone(ZoneId.systemDefault())
                    val whenText = GroveFormat.shortDate(at.toLocalDate(), at.toLocalDate(), locale) + " · " +
                        GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(context), locale)
                    // A page read in now was written another time: say which this is.
                    Caption(if (paperCaption != null) stringResource(R.string.diary_paper_read_in_at, whenText) else whenText)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = Space.gutter), contentAlignment = Alignment.Center) {
                if (starting) {
                    Box(Modifier.fillMaxWidth().height(2.dp).background(GroveTheme.colors.hairline))
                } else if (confirmCancel) {
                    // In place of the waveform, as Grove confirms everywhere (no dimmed dialogs).
                    InlineConfirm(
                        stringResource(R.string.diary_cancel_recording_title),
                        Modifier.fillMaxWidth().widthIn(max = 420.dp),
                        body = stringResource(R.string.diary_cancel_recording_body),
                        tone = Tone.Error,
                    ) {
                        PaperButton(stringResource(R.string.diary_keep_recording), onClick = { confirmCancel = false })
                        DangerButton(stringResource(R.string.diary_discard), onClick = {
                            confirmCancel = false
                            onCancel()
                        })
                    }
                } else {
                    Waveform(levels, Modifier.fillMaxWidth().widthIn(max = 328.dp).height(120.dp), inkLast = LevelHistory.INK_BARS)
                }
            }
            Row(
                Modifier.fillMaxWidth().height(220.dp).padding(bottom = 40.dp),
                horizontalArrangement = Arrangement.spacedBy(40.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (starting) {
                    Spacer(Modifier.width(Sizes.primary))
                } else {
                    CancelButton(onClick = { if (elapsedMs < DISCARD_UNDER_MS) onCancel() else confirmCancel = true })
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val stop = stringResource(R.string.diary_stop)
                    RecordButton(
                        state = if (starting) RecordState.Starting else RecordState.Recording,
                        onClick = onStop,
                        label = stop,
                        size = Sizes.stop,
                        stateLabel = if (starting) stringResource(R.string.diary_starting) else null,
                    )
                    // The button already says "Stop"; this is for the eye only.
                    Text(if (starting) "" else stop, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clearAndSetSemantics { })
                }
                if (starting) Spacer(Modifier.width(Sizes.primary)) else MarkButton(onMark)
            }
        }
    }

    /** Cancel: a paper circle with a cross, the mirror of Mark; captioned like it. */
    @Composable
    private fun CancelButton(onClick: () -> Unit) {
        Column(Modifier.width(Sizes.primary), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PaperCircleButton(icon = CoreR.drawable.ic_close, label = stringResource(R.string.diary_cancel_recording), onClick = onClick)
            Text(
                stringResource(R.string.diary_cancel),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
    }

    /** Mark: a paper circle; a tap ticks (haptic) and says "Marked" for a moment. */
    @Composable
    private fun MarkButton(onMark: () -> Unit) {
        val view = LocalView.current
        var marked by remember { mutableIntStateOf(0) }
        LaunchedEffect(marked) {
            if (marked > 0) {
                delay(1500)
                marked = 0
            }
        }
        Column(Modifier.width(Sizes.primary), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PaperCircleButton(
                icon = CoreR.drawable.ic_add,
                label = stringResource(R.string.diary_mark_description),
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onMark()
                    marked++
                },
            )
            Text(
                stringResource(if (marked > 0) R.string.diary_marked else R.string.diary_mark),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }

    @Composable
    private fun Caption(text: String) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xs),
        )
    }

    /**
     * Wrap-up A: the ink check and "Saved · m:ss" with when and where, then the optional mood
     * scale and words, Discard (only for a very short recording that never left the phone, D4)
     * and Done. Back is Done; leaving (Home, screen
     * off) writes the choice too ([flushWrapUp]). Nothing chosen writes nothing.
     */
    @Composable
    private fun WrapUpScreen(stage: Stage.WrapUp) {
        val scope = rememberCoroutineScope()
        val words by app.moodWords.words.collectAsState()
        val handle = remember(stage.entryId) { app.recording.lastSavedEntry()?.takeIf { it.entry.id == stage.entryId } }
        val saved = handle?.entry
        var choice by rememberSaveable(stage.entryId, stateSaver = WrapUpSaver) { mutableStateOf(WrapUp()) }
        var written by rememberSaveable(stage.entryId, stateSaver = WrapUpSaver) { mutableStateOf(WrapUp()) }
        var saveFailed by rememberSaveable(stage.entryId) { mutableStateOf(false) }
        var discardFailed by rememberSaveable(stage.entryId) { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }

        suspend fun write(target: WrapUp): Boolean {
            if (!target.needsWrite(written)) return true
            val ok = tryUpdate(handle) { target.applyTo(it) }
            if (ok) written = target
            return ok
        }

        fun done() {
            if (busy) return
            busy = true
            scope.launch {
                if (write(choice)) {
                    flushWrapUp = null
                    finish()
                } else {
                    saveFailed = true
                }
                busy = false
            }
        }

        // Back is Done; once a write has failed, Back leaves anyway (the recording is kept).
        BackHandler { if (saveFailed) finish() else done() }
        val current by rememberUpdatedState(choice)
        DisposableEffect(stage.entryId) {
            flushWrapUp = {
                val target = current
                // Process scope: this runs as the activity stops and must outlive it.
                app.scope.launch { if (write(target)) saveFailed = false }
            }
            // Gone without Done (a tile tap started the next recording, a rotation): write what
            // was chosen. Done and Discard clear flushWrapUp first, so they don't write twice.
            onDispose {
                flushWrapUp?.invoke()
                flushWrapUp = null
            }
        }

        val discardable = remember(stage.entryId) { canDiscard(stage.durationMs, app.sync.uploaded(stage.entryId)) }
        Screen(
            bottomBar = {
                Row(
                    Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.m, bottom = Space.l),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (discardable) {
                        QuietButton(
                            stringResource(R.string.diary_discard),
                            onClick = {
                                if (busy) return@QuietButton
                                busy = true
                                scope.launch {
                                    val gone = try {
                                        withContext(Dispatchers.IO) { app.discardLast() }
                                    } catch (e: Exception) {
                                        DiaryLog.w("discard failed: ${e.javaClass.simpleName}")
                                        false
                                    }
                                    if (gone) {
                                        flushWrapUp = null
                                        finish()
                                    } else {
                                        discardFailed = true
                                    }
                                    busy = false
                                }
                            },
                            icon = CoreR.drawable.ic_delete,
                            destructive = true,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    InkButton(stringResource(R.string.diary_done), onClick = ::done, large = true, modifier = Modifier.widthIn(min = 132.dp))
                }
            },
        ) {
            Column(Modifier.padding(start = Space.gutter, end = Space.gutter, top = 20.dp, bottom = Space.l)) {
                RecordingSaved(stage.durationMs, saved)
                if (saveFailed) {
                    Banner(
                        stringResource(R.string.diary_save_failed),
                        Tone.Error,
                        Modifier.padding(top = Space.l),
                        action = stringResource(R.string.diary_try_again),
                        onAction = { scope.launch { if (write(choice)) saveFailed = false } },
                    )
                }
                if (discardFailed) {
                    Banner(stringResource(R.string.diary_discard_failed), Tone.Error, Modifier.padding(top = Space.l))
                }
                MoodAndWords(
                    choice,
                    words,
                    onChange = { choice = it },
                    onAddWord = app.moodWords::add,
                    modifier = Modifier.padding(top = 28.dp),
                )
                if (discardable) {
                    Text(
                        stringResource(R.string.diary_discard_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 28.dp),
                    )
                }
            }
        }
    }

    /** The ink check, "Saved · 3:24" and "Sun 29 Nov · 21:12 · on this phone". */
    @Composable
    private fun RecordingSaved(durationMs: Long, entry: Entry?) {
        val context = LocalContext.current
        val locale = LocalConfiguration.current.locales[0]
        val caption = entry?.let {
            val at = Instant.ofEpochMilli(it.recordedAt).atZone(ZoneId.of(it.zone))
            stringResource(
                R.string.diary_saved_caption,
                GroveFormat.shortDate(at.toLocalDate(), LocalDate.now(), locale),
                GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(context), locale),
            )
        }
        SavedHeader(stringResource(R.string.diary_saved, GroveFormat.duration(durationMs)), caption)
    }

    @Composable
    private fun NeedsMicScreen(onAllow: () -> Unit, onClose: () -> Unit) {
        Screen(scroll = false) {
            TopLine(locked = remember { getSystemService(KeyguardManager::class.java).isKeyguardLocked }, input = null)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                StatusBlock(
                    icon = CoreR.drawable.ic_mic_off,
                    title = stringResource(R.string.diary_needs_mic_message),
                    body = stringResource(R.string.diary_needs_mic_body),
                ) {
                    InkButton(stringResource(R.string.diary_needs_mic_button), onClick = onAllow)
                    QuietButton(stringResource(R.string.diary_close), onClick = onClose)
                }
            }
        }
    }

    /**
     * A failure: "Couldn't start recording" with Try again when nothing got going, or
     * "Recording stopped" when a running one ended early (what came before is kept).
     */
    @Composable
    private fun ErrorScreen(reason: FailReason, onRetry: () -> Unit, onClose: () -> Unit) {
        val stopped = reason == FailReason.Storage || reason == FailReason.Encoder || reason == FailReason.Cancel
        val body = when (reason) {
            FailReason.Start -> R.string.diary_error_start_body
            FailReason.NoKey -> R.string.diary_error_no_key_body
            FailReason.Mic -> R.string.diary_error_mic_body
            FailReason.Background -> R.string.diary_error_background_body
            FailReason.Storage -> R.string.diary_error_storage_body
            FailReason.Encoder -> R.string.diary_error_encoder_body
            FailReason.Cancel -> R.string.diary_error_cancel_body
        }
        Screen(scroll = false) {
            TopLine(locked = false, input = null)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                StatusBlock(
                    icon = if (stopped) CoreR.drawable.ic_warning else CoreR.drawable.ic_mic_off,
                    title = stringResource(if (stopped) R.string.diary_error_stopped_title else R.string.diary_error_start_title),
                    body = stringResource(body),
                ) {
                    if (stopped) {
                        InkButton(stringResource(R.string.diary_close), onClick = onClose)
                    } else {
                        InkButton(stringResource(R.string.diary_try_again), onClick = onRetry)
                        QuietButton(stringResource(R.string.diary_close), onClick = onClose)
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_RECORD = "nixconf.grove.RECORD"
        const val EXTRA_SOURCE = "source"
        const val SOURCE_TILE = "tile"
        const val SOURCE_WIDGET = "widget"
        const val SOURCE_NUDGE = "nudge"
        const val SOURCE_APP = "app"
        const val SOURCE_NOTIFICATION = "notification"
        const val SOURCE_PAPER = "paper"
        const val EXTRA_PAPER_ENTRY = "paper_entry"
        const val EXTRA_PAPER_CAPTION = "paper_caption"
        private const val STATE_PAPER = "paper"

        // One PendingIntent request code per source, and the source in the Intent's data URI
        // too (not just the extra, which doesn't factor into Intent/PendingIntent identity) -
        // otherwise two sources sharing a request code and an otherwise-identical Intent
        // collide, and whichever PendingIntent was created first "wins" for every source after
        // it (the tile's and the widget's used to both resolve to request code 0).
        private const val REQUEST_CODE_TILE = 1
        private const val REQUEST_CODE_WIDGET = 2
        private const val REQUEST_CODE_NUDGE = 3
        private const val REQUEST_CODE_APP = 4
        private const val REQUEST_CODE_NOTIFICATION = 5

        private fun requestCodeFor(source: String) = when (source) {
            SOURCE_TILE -> REQUEST_CODE_TILE
            SOURCE_WIDGET -> REQUEST_CODE_WIDGET
            SOURCE_NUDGE -> REQUEST_CODE_NUDGE
            SOURCE_NOTIFICATION -> REQUEST_CODE_NOTIFICATION
            else -> REQUEST_CODE_APP
        }

        fun intentFor(context: Context, source: String): Intent =
            Intent(ACTION_RECORD, Uri.parse("grove://record?source=$source"), context, RecordActivity::class.java)
                .putExtra(EXTRA_SOURCE, source)

        /**
         * The paper loop's read-aloud step: records into [entryId] (the entry its photos made,
         * held in [GroveServices.paperEntry]) or, with none, a new paper entry; [caption] ("3
         * pages · step 2 of 3") on the top line.
         */
        fun paperIntent(context: Context, entryId: String?, caption: String): Intent =
            intentFor(context, SOURCE_PAPER).putExtra(EXTRA_PAPER_ENTRY, entryId.orEmpty()).putExtra(EXTRA_PAPER_CAPTION, caption)

        /**
         * A [PendingIntent] that opens [RecordActivity] for [source] - its own request code and
         * its own Intent data, so the tile's, the widget's, a nudge's and the recording
         * notification's PendingIntents never collide. Used directly by the tile (API 34+'s
         * `startActivityAndCollapse`), the widget (`RemoteViews.setOnClickPendingIntent`) and
         * the notifications.
         */
        fun recordIntent(context: Context, source: String): PendingIntent =
            PendingIntent.getActivity(context, requestCodeFor(source), intentFor(context, source), PendingIntent.FLAG_IMMUTABLE)
    }
}
