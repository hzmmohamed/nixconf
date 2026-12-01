package nixconf.grove.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.R as CoreR
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.GuessText
import nixconf.core.ui.InkButton
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.grove.CaptureKind
import nixconf.grove.Codec
import nixconf.grove.DiaryJson
import nixconf.grove.DiaryLog
import nixconf.grove.GroveServices
import nixconf.grove.Kind
import nixconf.grove.PaperSeal
import nixconf.grove.PhotoRole
import nixconf.grove.R
import nixconf.grove.RecState
import nixconf.grove.RecordActivity
import nixconf.grove.State
import nixconf.grove.WrittenOn
import nixconf.grove.needsUnlock
import nixconf.grove.totalDurationMs

private val PaperFlowSaver = listSaver<PaperFlowState, String>(save = { it.encode() }, restore = { PaperFlowState.decode(it) })

/**
 * From paper (mockup A "Guided steps" + C's "Save, next"; [PaperFlow] has the rules): per
 * entry, 1 Photograph the page ([CameraScreen]), 2 Read aloud (RecordActivity's own record
 * screen, which reports back through [GroveServices.paperRead]), 3 When was it written?
 * ([WrittenOnScreen]), then Saved with Next entry or Done; with the date unchanged from the
 * entry before, "Save, next" skips Saved. The entry is made by the first photo or the
 * recording, whichever comes first ([Kind.paper]); its handle is [GroveServices.paperEntry],
 * so every write needs only public keys, like capture. Leaving at any step keeps what was
 * captured: an entry not yet dated waits under "Needs a date".
 */
@Composable
internal fun PaperFlowScreen(app: GroveServices, onLeave: () -> Unit, onRequestUnlock: () -> Unit) {
    val context = LocalContext.current
    var flow by rememberSaveable(stateSaver = PaperFlowSaver) { mutableStateOf(PaperFlowState.start) }
    // This session: entries saved, and the written-on they all share (null once they differ).
    var saved by rememberSaveable { mutableIntStateOf(0) }
    var sharedJson by rememberSaveable { mutableStateOf<String?>(null) }
    var mixed by rememberSaveable { mutableStateOf(false) }
    // Each move into Read aloud gets a number; the record screen opens once per number.
    var readAttempt by rememberSaveable { mutableIntStateOf(0) }
    var readOpened by rememberSaveable { mutableIntStateOf(0) }
    var pages by rememberSaveable { mutableIntStateOf(0) }
    // The shots' thumbnails, in memory only (plaintext): gone with the process, never saved.
    val thumbs = remember { mutableStateListOf<ImageBitmap>() }
    // The shots being sealed into a new entry: held by [GroveServices.paperSeals], so it
    // survives the activity being recreated meanwhile (a turned phone).
    val seal by app.paperSeals.state.collectAsState()
    val creating = seal is PaperSeal.Sealing
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Shots of this entry that couldn't be sealed: said on the date step and Saved, where the
    // user is (not behind the record screen).
    var notKept by rememberSaveable { mutableIntStateOf(0) }

    // Quiet mode for the whole loop (spec §3 goal 6), entered to left; its reading aloud is a
    // recording on top (CaptureKind.Spoken), which holds quiet once the record screen covers this
    // one (the loop's own session pauses while Grove's Home activity is in the background).
    QuietWhileCapturing(app.quiet, CaptureKind.Paper)

    fun dispatch(event: PaperEvent) {
        flow = PaperFlow.next(flow, event)
        if (flow.step == PaperStep.Read && (event is PaperEvent.Shots || event == PaperEvent.SkipPhotos)) readAttempt++
        if (flow.step == PaperStep.Photos) {
            thumbs.clear()
            pages = 0
            notKept = 0
            app.paperEntry = null
        }
        error = null
    }

    fun leave() {
        dispatch(PaperEvent.Abandon)
        // A seal still finishing then doesn't move the loop on; its entry waits under "Needs a date".
        app.paperSeals.cancel()
        app.paperEntry = null
        onLeave()
    }

    val pagesFailed = stringResource(R.string.diary_paper_pages_failed)
    val saveFailed = stringResource(R.string.diary_paper_save_failed)
    val lost = stringResource(R.string.diary_paper_lost)

    // Step 1 done: the shots make the entry (Kind.paper, Done until a recording resumes it) and
    // are sealed into it, in the app's scope so a batch that has started finishes, before the
    // record screen opens: a failure is said here, with the page count right. The result goes
    // to [GroveServices.paperSeals], never to this composition, which may be gone by then.
    fun startEntry(shots: List<Shot>) {
        if (shots.isEmpty()) return
        val token = app.paperSeals.begin() ?: return
        app.scope.launch {
            var failure: Exception? = null
            val entry = withContext(Dispatchers.IO) {
                try {
                    app.store.create(Kind.paper, Codec.opus, ZoneId.systemDefault().id, active = false, state = State.Done)
                } catch (e: Exception) {
                    DiaryLog.w("paper entry not made: ${e.javaClass.simpleName}")
                    failure = e
                    null
                }
            }
            if (entry == null) {
                app.paperSeals.finish(token, PaperSeal.Failed(needsUnlock(failure)))
                return@launch
            }
            val kept = mutableListOf<Shot>()
            for (shot in shots) {
                val p = shot.prepared
                diaryIo(onRequestUnlock = {}, onFailure = {}) { entry.addPhoto(p.jpeg, PhotoRole.page, shot.source, p.width, p.height, p.takenAt) }
                    ?.let { kept += shot }
            }
            app.entriesChanged()
            val sealed = PaperSeal.Sealed(entry.entry.id, kept.size, shots.size - kept.size, kept.mapNotNull { it.thumb })
            if (app.paperSeals.finish(token, sealed)) app.paperEntry = entry
        }
    }
    // The seal's result, whichever composition started it: on to Read aloud, or what went wrong.
    LaunchedEffect(seal) {
        when (val s = app.paperSeals.take()) {
            is PaperSeal.Sealed -> {
                if (flow.step != PaperStep.Photos) return@LaunchedEffect
                dispatch(PaperEvent.Shots(s.entryId))
                pages = s.kept
                notKept = s.notKept
                thumbs.addAll(s.thumbs)
            }
            is PaperSeal.Failed -> if (s.needsUnlock) onRequestUnlock() else error = pagesFailed
            else -> Unit
        }
    }

    // Step 3: writes the written-on (Save, or Save, next), then moves on. The event carries the
    // value written; picks are blocked while it is on its way ([busy]).
    fun save(event: PaperEvent) {
        if (busy) return
        val w = PaperFlow.saves(flow, event) ?: return
        val handle = app.paperEntry?.takeIf { it.entry.id == flow.entryId }
        if (handle == null) {
            error = lost
            return
        }
        busy = true
        app.scope.launch {
            val ok = diaryIo(onRequestUnlock, { error = saveFailed }) { handle.update { it.copy(writtenOn = w) } }
            busy = false
            if (ok == null) return@launch
            val json = DiaryJson.encodeToString(WrittenOn.serializer(), w)
            if (saved > 0 && sharedJson != json) mixed = true
            sharedJson = json
            saved++
            app.entriesChanged()
            dispatch(event)
        }
    }

    // Step 2: the record screen opens by itself; how it ended comes back here.
    val step = flow.step
    val captionPages = if (pages > 0) pluralStringResource(R.plurals.diary_paper_pages_step, pages, pages) else stringResource(R.string.diary_paper_no_pages_step)
    LaunchedEffect(readAttempt, step) {
        if (step != PaperStep.Read || readOpened == readAttempt) return@LaunchedEffect
        readOpened = readAttempt
        app.paperRead.value = null
        context.startActivity(RecordActivity.paperIntent(context, flow.entryId, captionPages))
    }
    val read by app.paperRead.collectAsState()
    LaunchedEffect(read, step) {
        // The flow itself, not [read]: that copy can lag behind the clear just before a launch.
        val r = app.paperRead.value ?: return@LaunchedEffect
        if (step != PaperStep.Read || (flow.entryId != null && r.entryId != flow.entryId)) return@LaunchedEffect
        app.paperRead.value = null
        dispatch(PaperEvent.ReadDone(r.entryId.takeIf { r.kept }, LocalDate.now()))
    }
    // The record screen gone before the reading ended (Back, then the notification's Stop):
    // a saved recording into this loop's own photos entry still counts as read.
    val recState by app.recording.state.collectAsState()
    LaunchedEffect(recState, step) {
        val saved = recState as? RecState.Saved ?: return@LaunchedEffect
        val id = flow.entryId ?: return@LaunchedEffect
        if (step != PaperStep.Read || saved.entryId != id || app.paperEntry?.entry?.id != id || readOpened != readAttempt) return@LaunchedEffect
        if (app.paperEntry?.entry?.totalDurationMs() == null) return@LaunchedEffect
        app.paperRead.value = null
        dispatch(PaperEvent.ReadDone(id, LocalDate.now()))
    }

    BackHandler(enabled = step != PaperStep.Photos || creating) { leave() }

    val entryNo = saved + 1
    when (step) {
        PaperStep.Photos -> if (creating) {
            StatusPage(onBack = ::leave, title = stringResource(R.string.diary_paper_photograph)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    CircularProgressIndicator(color = GroveTheme.colors.accent)
                    Text(stringResource(R.string.diary_paper_sealing), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            CameraScreen(
                onShots = ::startEntry,
                onCancel = ::leave,
                title = stringResource(R.string.diary_paper_photograph),
                subtitle = stringResource(R.string.diary_paper_step, entryNo, 1),
                primaryLabel = stringResource(R.string.diary_paper_read_aloud),
                primaryIcon = CoreR.drawable.ic_mic,
                emptyCaption = stringResource(R.string.diary_paper_camera_caption),
                skipLabel = stringResource(R.string.diary_paper_skip),
                onSkip = { dispatch(PaperEvent.SkipPhotos) },
                // Quiet covers the paper loop too; airplane and Wi-Fi a tap from their switches (A).
                chips = { CaptureChipsBar(app, Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, bottom = Space.s)) },
            )
        }
        PaperStep.Read -> {
            // A reading into the photos entry that failed partway left its audio, which may
            // already be on the brain (immutable there): no second reading, only going on.
            val failedAudio = remember(flow.entryId, recState) {
                val id = flow.entryId
                id != null && app.paperEntry?.takeIf { it.entry.id == id }?.hasAudio() == true
            }
            ReadStep(
                subtitle = stringResource(R.string.diary_paper_step, entryNo, 2),
                error = error,
                onStart = if (failedAudio) null else ({
                    // After a process restart the photos entry's handle is gone: reading again
                    // would make a second entry, so say where this one waits instead.
                    if (flow.entryId != null && app.paperEntry?.entry?.id != flow.entryId) error = lost else readAttempt++
                }),
                // Not while a reading into this entry is still going: its Stop brings the loop on.
                onSkip = flow.entryId?.takeIf { recState !is RecState.Starting && recState !is RecState.Recording }
                    ?.let { id -> { dispatch(PaperEvent.ReadDone(id, LocalDate.now())) } },
                onClose = ::leave,
            )
        }
        PaperStep.WrittenOn -> {
            val value = flow.writtenOn ?: return
            WrittenOnScreen(
                value = value,
                onChange = { if (!busy) dispatch(PaperEvent.Pick(it)) },
                enabled = !busy,
                onBack = ::leave,
                subtitle = stringResource(R.string.diary_paper_step, entryNo, 3),
                previous = flow.previous,
                leading = thumbs.firstOrNull()?.let { t -> { PhotoTile(Thumb.Ready(t), 40.dp, 56.dp) } },
                hint = if (flow.previous == null) stringResource(R.string.diary_written_on_today_hint) else null,
                banner = {
                    error?.let { Banner(it, Tone.Error, Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.m)) }
                    NotKeptBanner(notKept)
                },
                bottom = {
                    Row(Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.m, bottom = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        if (PaperFlow.canSaveNext(flow)) {
                            // C's one tap: the date matches the entry before, so straight on to the next page.
                            PaperButton(stringResource(R.string.diary_save), onClick = { save(PaperEvent.Save(value)) }, enabled = !busy, large = true)
                            InkButton(
                                stringResource(R.string.diary_save_next),
                                onClick = { save(PaperEvent.SaveNext(value)) },
                                modifier = Modifier.weight(1f),
                                icon = CoreR.drawable.ic_photo_camera,
                                enabled = !busy,
                                large = true,
                            )
                        } else {
                            InkButton(stringResource(R.string.diary_save), onClick = { save(PaperEvent.Save(value)) }, modifier = Modifier.weight(1f), enabled = !busy, large = true)
                        }
                    }
                },
            )
        }
        PaperStep.Saved -> SavedStep(
            app = app,
            writtenOn = flow.writtenOn,
            pages = pages,
            thumbs = thumbs,
            sessionCount = saved,
            sessionShared = if (mixed) null else flow.writtenOn,
            notKept = notKept,
            onNext = { dispatch(PaperEvent.NextEntry) },
            onDone = ::leave,
        )
    }
}

/** Shots of this entry that couldn't be sealed ([count] > 0): add them later from the entry. */
@Composable
private fun NotKeptBanner(count: Int, modifier: Modifier = Modifier) {
    if (count <= 0) return
    Banner(
        pluralStringResource(R.plurals.diary_paper_pages_not_kept, count, count),
        Tone.Warning,
        modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.m),
    )
}

/**
 * Step 2 as DiaryActivity shows it: behind the record screen, and what is left when it closed
 * without a result (a failure, Back): start the reading again (no [onStart] once a failed
 * reading left audio), go on without one (when photos made the entry), or close.
 */
@Composable
private fun ReadStep(subtitle: String, error: String?, onStart: (() -> Unit)?, onSkip: (() -> Unit)?, onClose: () -> Unit) {
    Screen(
        topBar = {
            TopBar(
                stringResource(R.string.diary_paper_read_aloud),
                nav = NavIcon.Close,
                navLabel = stringResource(R.string.diary_close),
                onNav = onClose,
                subtitle = subtitle,
            )
        },
        scroll = false,
    ) {
        error?.let { Banner(it, Tone.Error, Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.m)) }
        Centered {
            StatusBlock(
                icon = CoreR.drawable.ic_mic,
                title = stringResource(R.string.diary_paper_read_title),
                body = stringResource(R.string.diary_paper_read_body),
            ) {
                if (onStart != null) {
                    InkButton(stringResource(R.string.diary_paper_read_start), onClick = onStart, icon = CoreR.drawable.ic_mic)
                    if (onSkip != null) QuietButton(stringResource(R.string.diary_paper_read_skip), onClick = onSkip)
                } else if (onSkip != null) {
                    // The only way on: the main action.
                    InkButton(stringResource(R.string.diary_paper_read_skip), onClick = onSkip)
                }
            }
        }
    }
}

/**
 * Saved (mockup A): the ink check, "Saved · 0:52" over "Written ~Spring 2019 · 3 pages", the
 * pages, this session's count, and where the next entry starts; Done or Next entry. No mood.
 */
@Composable
private fun SavedStep(
    app: GroveServices,
    writtenOn: WrittenOn?,
    pages: Int,
    thumbs: List<ImageBitmap>,
    sessionCount: Int,
    sessionShared: WrittenOn?,
    notKept: Int,
    onNext: () -> Unit,
    onDone: () -> Unit,
) {
    val entry = app.paperEntry?.entry
    val total = entry?.totalDurationMs()
    val label = writtenOn?.let { writtenOnLabel(it) }
    val guess = writtenOn?.guess == true
    val caption = label?.let {
        val written = stringResource(R.string.diary_paper_saved_caption, it)
        if (pages > 0) written + " · " + pluralStringResource(R.plurals.diary_pages, pages, pages) else written
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Screen(
        bottomBar = {
            Row(Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.m, bottom = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PaperButton(stringResource(R.string.diary_done), onClick = onDone, large = true)
                InkButton(stringResource(R.string.diary_next_entry), onClick = onNext, modifier = Modifier.weight(1f), icon = CoreR.drawable.ic_photo_camera, large = true)
            }
        },
    ) {
        NotKeptBanner(notKept, Modifier.padding(top = Space.l))
        Column(Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.xl)) {
            SavedHeader(
                if (total != null) stringResource(R.string.diary_saved, GroveFormat.duration(total)) else stringResource(R.string.diary_saved_typed),
                caption,
                captionGuess = label?.let { l -> caption?.let { GroveFormat.guessRange(it, l, guess) } },
            )
            if (thumbs.isNotEmpty()) {
                Row(Modifier.padding(top = Space.xl), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    for (t in thumbs.take(4)) PhotoTile(Thumb.Ready(t), 64.dp, 88.dp)
                }
            }
            Column(
                Modifier
                    .padding(top = 28.dp)
                    .fillMaxWidth()
                    .border(Border.hairline, GroveTheme.colors.hairline, RoundedCornerShape(Radius.panel))
                    .padding(horizontal = Space.l, vertical = Space.m),
            ) {
                Text(stringResource(R.string.diary_paper_session), style = MaterialTheme.typography.labelLarge)
                val count = pluralStringResource(R.plurals.diary_paper_session_count, sessionCount, sessionCount)
                val shared = sessionShared?.let { writtenOnLabel(it) }
                val line = if (shared != null && sessionCount > 1) stringResource(R.string.diary_paper_session_all, count, shared) else count
                GuessText(
                    line,
                    if (shared != null && sessionShared?.guess == true) line.lastIndexOf(shared).takeIf { it >= 0 }?.let { it until it + shared.length } else null,
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted,
                )
            }
            if (label != null) {
                val hint = stringResource(R.string.diary_paper_next_hint, label)
                GuessText(
                    hint,
                    GroveFormat.guessRange(hint, label, guess),
                    Modifier.padding(top = Space.l),
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted,
                )
            }
        }
    }
}
