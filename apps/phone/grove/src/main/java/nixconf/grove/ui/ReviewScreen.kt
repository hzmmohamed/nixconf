package nixconf.grove.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.R as CoreR
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.DayHeader
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.InkCircleButton
import nixconf.core.ui.MoodMark
import nixconf.core.ui.MoodSteps
import nixconf.core.ui.NameChip
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.PaperCircleButton
import nixconf.core.ui.PaperSnackbarHost
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.RecordButton
import nixconf.core.ui.RecordState
import nixconf.core.ui.Screen
import nixconf.core.ui.Sizes
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.core.ui.TopBarAction
import nixconf.core.ui.showPaper
import nixconf.grove.About
import nixconf.grove.DiaryLog
import nixconf.grove.Entry
import nixconf.grove.EntryStatus
import nixconf.grove.GroveServices
import nixconf.grove.Kind
import nixconf.grove.NameBook
import nixconf.grove.NameDecision
import nixconf.grove.NameItem
import nixconf.grove.NameState
import nixconf.grove.NotTold
import nixconf.grove.Note
import nixconf.grove.R
import nixconf.grove.RecordActivity
import nixconf.grove.ReviewInput
import nixconf.grove.ReviewView
import nixconf.grove.ReviewWeek
import nixconf.grove.Source
import nixconf.grove.journalDay
import nixconf.grove.needsUnlock
import nixconf.grove.reviewView
import nixconf.grove.sync.Analysis
import nixconf.grove.sync.Transcript
import nixconf.grove.totalDurationMs
import nixconf.grove.wordCount

// The weekly Review (1A one page, 2A day marks, 3A inline chips): tell the week first, then
// look at it. It opens from what the phone holds (entries, the sealed transcript and analysis
// caches, names.pdy); only the per-entry status refresh needs the brain. Everything decrypted
// lives in this screen's memory and goes when it stops, as on the Entry screen.

/** The last day of the week starting [week] (null: the current one, ending [today]): what [ReviewWeek.range] takes. */
internal fun reviewLastDay(week: LocalDate?, today: LocalDate): LocalDate = week?.plusDays(6) ?: today

/**
 * The week starting [start] as the Review's page holds it: null (the current week) once it
 * reaches [currentFrom], the first day of [ReviewWeek.range] today. That range may be a
 * telling's, so a week is earlier only if it starts before it.
 */
internal fun reviewWeekOf(start: LocalDate, currentFrom: LocalDate): LocalDate? = start.takeIf { it < currentFrom }

/** The ids the Review reads caches for: the week's entries (as [reviewView] counts them) and its tellings. */
internal fun reviewIds(entries: List<Entry>, range: About.Range): List<String> {
    val from = LocalDate.parse(range.from)
    val to = LocalDate.parse(range.to)
    val week = entries.filter { !it.hidden && !ReviewWeek.isTelling(it) && it.journalDay()?.let { day -> day in from..to } == true }
    return (week + ReviewWeek.tellings(entries, range)).map { it.id }.distinct()
}

/** The spoken ones of [tellings] with no transcript among [transcribed]: the ones to ask the brain about again. */
internal fun untranscribedTellings(tellings: List<Entry>, transcribed: Set<String>): List<String> =
    tellings.filter { it.kind == Kind.spoken && it.id !in transcribed }.map { it.id }

/** What the Review read from the phone's caches and sync state, by entry id. */
internal data class ReviewCaches(
    val analyses: Map<String, Analysis> = emptyMap(),
    val transcripts: Map<String, Transcript> = emptyMap(),
    val etags: Map<String, String?> = emptyMap(),
    val statuses: Map<String, EntryStatus> = emptyMap(),
)

/**
 * The caches of [ids], each read on its own: one that won't open is left out (logged by class
 * only) and the rest still read. A lock ([needsUnlock]) is thrown, as nothing more will open.
 */
internal fun readReviewCaches(
    ids: List<String>,
    analysis: (String) -> Analysis?,
    transcript: (String) -> Transcript?,
    etag: (String) -> String?,
    status: (String) -> EntryStatus?,
): ReviewCaches {
    val analyses = HashMap<String, Analysis>()
    val transcripts = HashMap<String, Transcript>()
    val etags = HashMap<String, String?>()
    val statuses = HashMap<String, EntryStatus>()
    for (id in ids) {
        etags[id] = etag(id)
        status(id)?.let { statuses[id] = it }
        try {
            analysis(id)?.let { analyses[id] = it }
        } catch (e: Exception) {
            if (needsUnlock(e)) throw e
            DiaryLog.w("review: an analysis is unreadable: ${e.javaClass.simpleName}")
        }
        try {
            transcript(id)?.let { transcripts[id] = it }
        } catch (e: Exception) {
            if (needsUnlock(e)) throw e
            DiaryLog.w("review: a transcript is unreadable: ${e.javaClass.simpleName}")
        }
    }
    return ReviewCaches(analyses, transcripts, etags, statuses)
}

/** What the telling card says after its day and time. */
internal enum class TellingNote { None, Transcribing, UploadsWhenBack }

/**
 * A spoken telling not [transcribed] yet, once sync is [paired]: still on the phone while the
 * brain is [offline] and it isn't [uploaded], else being transcribed there.
 */
internal fun tellingNote(spoken: Boolean, transcribed: Boolean, paired: Boolean, uploaded: Boolean, offline: Boolean): TellingNote = when {
    !spoken || transcribed || !paired -> TellingNote.None
    !uploaded && offline -> TellingNote.UploadsWhenBack
    else -> TellingNote.Transcribing
}

private sealed interface ReviewLoad {
    data object Loading : ReviewLoad
    data object Locked : ReviewLoad
    data object Failed : ReviewLoad
    data class Ready(val entries: List<Entry>) : ReviewLoad
}

/**
 * The weekly Review of the week starting [week] (null: the current one). The top bar's arrows
 * call [onWeek] with the week before or after (null again once it is the current one, where
 * next is off; the current range may be a telling's). Until the week is told it asks for the
 * telling ([RecordActivity.reviewIntent], or [onWrite]); then it is one page: the tellings, the brain's notes, the mood by day, what
 * came up more than once, places and events, and what the telling left out. A name's ✓ keeps
 * it, ✕ drops it (in every week, with Undo); tapping it opens [NameSheet]. A quote opens its
 * entry at the sentence ([onOpenEntry]); ▶ plays it in place. Locked, it shows Home's status block.
 */
@Composable
internal fun ReviewScreen(
    app: GroveServices,
    lifecycle: Lifecycle,
    globalReload: Int,
    week: LocalDate?,
    onWeek: (LocalDate?) -> Unit,
    onClose: () -> Unit,
    onWrite: (About.Range) -> Unit,
    onOpenEntry: (id: String, atMs: Long?) -> Unit,
    onRequestUnlock: () -> Unit,
) {
    val context = LocalContext.current
    val today = LocalDate.now()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val syncView by app.sync.view.collectAsState()
    val started = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }

    var load by remember { mutableStateOf<ReviewLoad>(ReviewLoad.Loading) }
    var caches by remember { mutableStateOf<ReviewCaches?>(null) }
    val updateFailed = stringResource(R.string.diary_update_failed)
    // The keep/drop book: null until opened; read-only when names.pdy is there but won't open,
    // so nothing is ever saved over it ([ReviewBook]).
    val names = remember {
        ReviewBook { book ->
            diaryIo(onRequestUnlock, { scope.launch { snackbar.showPaper(updateFailed) } }) { app.names.save(book) } != null
        }
    }
    val openBook by names.open.collectAsState()
    val book = openBook?.book
    val readOnly = openBook?.readOnly == true
    var cacheToken by remember { mutableIntStateOf(0) }
    var refreshed by remember { mutableStateOf(false) }
    // Returns to the foreground, and the last one whose untranscribed tellings were asked about.
    var foregrounds by remember { mutableIntStateOf(0) }
    var tellingsAsked by remember { mutableIntStateOf(0) }
    // Which name's sheet is open ("kind:folded"): in memory only, never in saved state.
    var sheet by remember { mutableStateOf<String?>(null) }
    val playback = remember { SentencePlayback(app) }

    LaunchedEffect(globalReload) {
        val result = when (val state = loadEntries(app)) {
            is HomeLoadState.Loaded -> ReviewLoad.Ready(state.listed.mapNotNull { it.entry })
            is HomeLoadState.Locked -> ReviewLoad.Locked
            is HomeLoadState.Failed -> ReviewLoad.Failed
            HomeLoadState.Loading -> ReviewLoad.Loading
        }
        if (started()) load = result
    }
    val entries = (load as? ReviewLoad.Ready)?.entries
    val range = remember(entries, week, today) { ReviewWeek.range(entries.orEmpty(), reviewLastDay(week, today)) }
    val ids = remember(entries, range) { entries?.let { reviewIds(it, range) } }

    // The caches, again after each sync pass (a transcript or an analysis may have come in)
    // and after an unlock (Root's reload).
    LaunchedEffect(ids, syncView.lastSyncedAt, cacheToken, globalReload) {
        val wanted = ids ?: return@LaunchedEffect
        val read = withContext(Dispatchers.IO) {
            try {
                val privateKey by lazy { app.keys.privateKey() }
                readReviewCaches(
                    wanted,
                    analysis = { app.sync.analysis(it, privateKey) },
                    transcript = { app.sync.transcript(it, privateKey) },
                    etag = { app.sync.entrySync(it)?.cachedEtag },
                    status = { id -> app.sync.entrySync(id)?.let { EntryStatus(it.transcript?.status, it.analysis?.status) } },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiaryLog.w("review caches: ${e.javaClass.simpleName}")
                if (needsUnlock(e)) null else ReviewCaches()
            }
        }
        if (!started()) return@LaunchedEffect
        if (read == null) load = ReviewLoad.Locked else caches = read
    }

    // The book, once per load of the entries.
    LaunchedEffect(entries != null, globalReload) {
        if (entries == null) return@LaunchedEffect
        val opened = withContext(Dispatchers.IO) {
            try {
                OpenBook(app.names.load(app.keys.privateKey()), readOnly = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiaryLog.w("names unreadable: ${e.javaClass.simpleName}")
                if (needsUnlock(e)) null else OpenBook(NameBook(), readOnly = true)
            }
        }
        if (!started()) return@LaunchedEffect
        if (opened == null) load = ReviewLoad.Locked else names.opened(opened)
    }

    // Once on open, when paired: how these entries stand on the brain now, then read again.
    LaunchedEffect(ids, syncView.paired) {
        val wanted = ids ?: return@LaunchedEffect
        if (refreshed || !syncView.paired || wanted.isEmpty()) return@LaunchedEffect
        refreshed = true
        withContext(Dispatchers.IO) {
            try {
                app.sync.refreshEntries(wanted)
            } catch (e: Exception) {
                DiaryLog.w("review refresh failed: ${e.javaClass.simpleName}")
            }
        }
        cacheToken++
    }

    // Back in the foreground (often from recording it) with a telling not transcribed yet: how it
    // stands now, so its transcript and analysis are fetched without waiting for another pass.
    // On open, the refresh above already asks about every id.
    LaunchedEffect(foregrounds, caches, syncView.paired) {
        val read = caches ?: return@LaunchedEffect
        val current = entries ?: return@LaunchedEffect
        if (tellingsAsked == foregrounds || !syncView.paired) return@LaunchedEffect
        val waiting = untranscribedTellings(ReviewWeek.tellings(current, range), read.transcripts.keys)
        tellingsAsked = foregrounds
        if (waiting.isEmpty()) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            try {
                app.sync.refreshEntries(waiting)
            } catch (e: Exception) {
                DiaryLog.w("review telling refresh failed: ${e.javaClass.simpleName}")
            }
        }
        cacheToken++
    }

    DisposableEffect(Unit) { onDispose { playback.release() } }
    OnStopAndRestart(lifecycle, onStop = {
        playback.release()
        load = ReviewLoad.Loading
        caches = null
        names.clear()
        sheet = null
    }, onRestart = { foregrounds++ })
    val playing by playback.playing.collectAsState()
    val playError by playback.error.collectAsState()
    val playFailed = stringResource(R.string.diary_play_failed)
    LaunchedEffect(playError) {
        val err = playError ?: return@LaunchedEffect
        if (needsUnlock(err)) onRequestUnlock() else snackbar.showPaper(playFailed)
    }
    fun play(id: String, startMs: Long, endMs: Long?) {
        if (playing == id to startMs) playback.release() else playback.play(id, startMs, endMs)
    }

    fun editBook(edit: (NameBook) -> NameBook) {
        scope.launch { names.edit(edit) }
    }
    val droppedMessage = stringResource(R.string.diary_review_dropped)
    val undoLabel = stringResource(R.string.diary_undo)
    fun keep(item: NameItem) = editBook { it.keep(item.kind, item.shown, System.currentTimeMillis()) }
    fun drop(item: NameItem) {
        scope.launch {
            // What it was before, read under the book's lock with the drop itself.
            var previous: NameDecision? = null
            val dropped = names.edit {
                previous = it.get(item.kind, item.shown)
                it.drop(item.kind, item.shown, System.currentTimeMillis())
            }
            if (!dropped) return@launch
            val undo = snackbar.showPaper(droppedMessage.format(ReviewText.isolate(item.shown)), undoLabel)
            if (undo == SnackbarResult.ActionPerformed) editBook { it.set(item.kind, item.shown, previous) }
        }
    }

    val offline = SyncText.status(syncView) == SyncText.Status.Offline
    val brain = syncView.pairing?.label.orEmpty()
    fun record() = context.startActivity(RecordActivity.reviewIntent(context, range))

    val locale = LocalConfiguration.current.locales[0]
    val currentFrom = remember(entries, today) { LocalDate.parse(ReviewWeek.range(entries.orEmpty(), today).from) }
    val topBar = @Composable {
        TopBar(
            stringResource(R.string.diary_review_title),
            nav = NavIcon.Close,
            navLabel = stringResource(R.string.diary_close),
            onNav = onClose,
            subtitle = ReviewText.rangeLabel(range, locale),
            actions = listOf(
                TopBarAction(CoreR.drawable.ic_chevron_left, stringResource(R.string.diary_review_previous_week)) {
                    onWeek(reviewWeekOf(LocalDate.parse(range.from).minusDays(7), currentFrom))
                },
                TopBarAction(CoreR.drawable.ic_chevron_right, stringResource(R.string.diary_review_next_week), enabled = LocalDate.parse(range.from) < currentFrom) {
                    onWeek(reviewWeekOf(LocalDate.parse(range.from).plusDays(7), currentFrom))
                },
            ),
        )
    }

    val current = entries
    val view = remember(current, caches, book, week, today) {
        val read = caches
        val names = book
        if (current == null || read == null || names == null) {
            null
        } else {
            reviewView(ReviewInput(current, read.analyses, read.transcripts, read.etags, read.statuses, names, reviewLastDay(week, today)))
        }
    }

    when {
        load is ReviewLoad.Locked -> Screen(topBar = topBar, scroll = false) {
            Centered {
                StatusBlock(
                    icon = CoreR.drawable.ic_lock,
                    title = stringResource(R.string.diary_locked_message),
                    body = stringResource(R.string.diary_locked_body),
                ) {
                    InkButton(stringResource(R.string.diary_unlock_button), onClick = onRequestUnlock)
                }
            }
        }
        load is ReviewLoad.Failed -> Screen(topBar = topBar, scroll = false) {
            Centered { StatusBlock(icon = CoreR.drawable.ic_warning, title = stringResource(R.string.diary_load_failed)) }
        }
        view == null || current == null -> Screen(topBar = topBar, scroll = false) {
            Centered { CircularProgressIndicator(color = GroveTheme.colors.accent) }
        }
        view.tellings.isEmpty() -> Screen(topBar = topBar, scroll = false) {
            TellFirst(onRecord = ::record, onWrite = { onWrite(range) })
        }
        else -> {
            Screen(
                topBar = topBar,
                bottomBar = { ReviewBottomBar(onAdd = ::record, onDone = onClose) },
                snackbarHost = { PaperSnackbarHost(snackbar) },
            ) {
                ReviewPage(
                    view = view,
                    entries = current,
                    caches = caches ?: ReviewCaches(),
                    today = today,
                    readOnly = readOnly,
                    offline = offline,
                    brain = brain,
                    paired = syncView.paired,
                    uploaded = app.sync::uploaded,
                    playing = playing,
                    onPlay = ::play,
                    onAdd = ::record,
                    onOpenName = { sheet = "${it.kind}:${it.folded}" },
                    onKeep = ::keep,
                    onDrop = ::drop,
                    onOpenEntry = onOpenEntry,
                )
            }
            val open = sheet?.let { key -> (view.cameUp + view.cameUpMore + view.placesEvents).firstOrNull { "${it.kind}:${it.folded}" == key } }
            if (open != null) {
                NameSheet(
                    item = open,
                    wantToReturn = book?.get(open.kind, open.shown)?.wantToReturn == true,
                    readOnly = readOnly,
                    playing = playing,
                    onPlay = { source -> source.startMs?.let { play(source.entryId, it, source.endMs) } },
                    onWantToReturn = { on -> editBook { it.wantToReturn(open.kind, open.shown, on, System.currentTimeMillis()) } },
                    onKeep = {
                        sheet = null
                        keep(open)
                    },
                    onDrop = {
                        sheet = null
                        drop(open)
                    },
                    onDismiss = { sheet = null },
                )
            }
        }
    }
}

/** `tell`: nothing about the week yet, only the ask. */
@Composable
private fun ColumnScope.TellFirst(onRecord: () -> Unit, onWrite: () -> Unit) {
    Column(
        Modifier.weight(1f).fillMaxWidth().padding(horizontal = Space.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.m, Alignment.CenterVertically),
    ) {
        Text(
            stringResource(R.string.diary_review_tell_title),
            style = MaterialTheme.typography.headlineSmall.copy(textAlign = TextAlign.Center),
        )
        Text(
            stringResource(R.string.diary_review_tell_body),
            style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Column(
        Modifier.fillMaxWidth().padding(bottom = Space.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        val record = stringResource(R.string.diary_record_button)
        RecordButton(RecordState.Idle, onClick = onRecord, label = record, size = Sizes.stop)
        // The circle above already says it.
        Text(record, Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.titleMedium)
        QuietButton(stringResource(R.string.diary_review_write_instead), onClick = onWrite)
    }
}

/** `Add to it` and `Done`, on a hairline. */
@Composable
private fun ReviewBottomBar(onAdd: () -> Unit, onDone: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = Border.hairline, color = GroveTheme.colors.hairline)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            PaperButton(stringResource(R.string.diary_review_add_to_it), onClick = onAdd, modifier = Modifier.weight(1f), icon = CoreR.drawable.ic_mic, large = true)
            InkButton(stringResource(R.string.diary_done), onClick = onDone, modifier = Modifier.weight(1f), large = true)
        }
    }
}

/** `look` (and `reading`, `offline`, which only add the notes above): the week on one page. */
@Composable
private fun ReviewPage(
    view: ReviewView,
    entries: List<Entry>,
    caches: ReviewCaches,
    today: LocalDate,
    readOnly: Boolean,
    offline: Boolean,
    brain: String,
    paired: Boolean,
    uploaded: (String) -> Boolean,
    playing: Pair<String, Long>?,
    onPlay: (id: String, startMs: Long, endMs: Long?) -> Unit,
    onAdd: () -> Unit,
    onOpenName: (NameItem) -> Unit,
    onKeep: (NameItem) -> Unit,
    onDrop: (NameItem) -> Unit,
    onOpenEntry: (id: String, atMs: Long?) -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val is24 = GroveFormat.is24Hour(context)

    Column(Modifier.padding(top = Space.xs), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        for (telling in view.tellings) {
            TellingCard(
                telling = telling,
                today = today,
                note = tellingNote(telling.kind == Kind.spoken, telling.id in caches.transcripts, paired && brain.isNotEmpty(), uploaded(telling.id), offline),
                brain = brain,
                playing = playing?.first == telling.id,
                onPlay = { onPlay(telling.id, 0L, null) },
                onAdd = onAdd,
            )
        }
    }

    if (offline || readOnly || view.notes.isNotEmpty()) {
        Column(
            Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.m),
            verticalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            if (offline) Banner(stringResource(R.string.diary_review_offline, brain), Tone.Info, icon = CoreR.drawable.ic_cloud_off)
            // names.pdy is there but won't open: nothing is saved over it, so ✓ and ✕ are gone.
            if (readOnly) Banner(stringResource(R.string.diary_review_names_unreadable), Tone.Warning)
            for (note in view.notes) {
                val at = ReviewText.dayTime(Instant.ofEpochMilli(note.entry.recordedAt).atZone(ZoneId.of(note.entry.zone)), is24, locale)
                when (note.note) {
                    Note.WaitingForGpu -> Banner(stringResource(R.string.diary_review_note_gpu, at, brain), Tone.Info, icon = CoreR.drawable.ic_hourglass)
                    Note.Reading -> Banner(stringResource(R.string.diary_review_note_reading, at, brain), Tone.Info)
                    Note.CouldNotRead -> Banner(stringResource(R.string.diary_review_note_failed, at, brain), Tone.Warning)
                }
            }
        }
    }

    // Mood by day (2A); a day's entries under the legend once it is tapped.
    DayHeader(pluralStringResource(R.plurals.diary_review_mood_header, view.entryCount, view.entryCount))
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedDay = selected?.let(LocalDate::parse)?.takeIf { day -> view.moodDays.any { it.date == day && it.entries > 0 } }
    MoodDays(view.moodDays, today, selectedDay, onSelect = { day -> selected = if (day == selectedDay) null else day.toString() })
    MoodLegend(noMood = view.moodDays.any { it.entries > 0 && it.scale == null })
    if (selectedDay != null) {
        val told = view.tellings.map { it.id }.toSet()
        val onDay = entries.filter { !it.hidden && it.id !in told && it.journalDay() == selectedDay }.sortedByDescending { it.recordedAt }
        Column(Modifier.padding(top = Space.s)) {
            for (entry in onDay) JournalRow(entry, today, caches.analyses[entry.id]?.moodGuess, onClick = { onOpenEntry(entry.id, null) })
        }
    }

    if (view.cameUp.isNotEmpty()) {
        DayHeader(stringResource(R.string.diary_review_came_up))
        var all by rememberSaveable { mutableStateOf(false) }
        for (item in if (all) view.cameUp + view.cameUpMore else view.cameUp) {
            CameUpRow(item, locale, readOnly, onOpen = { onOpenName(item) }, onKeep = { onKeep(item) }, onDrop = { onDrop(item) })
        }
        if (view.cameUpMore.isNotEmpty() && !all) {
            QuietButton(stringResource(R.string.diary_review_show_all), onClick = { all = true }, modifier = Modifier.padding(horizontal = Space.s))
        }
    }

    // Places and events (3A): the chips where they are, ✓ and ✕ on the suggested ones.
    if (view.placesEvents.isNotEmpty()) {
        DayHeader(stringResource(R.string.diary_review_places))
        FlowRow(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            for (item in view.placesEvents) {
                ReviewChip(item, nameKindIcon(item.kind), readOnly, onOpen = { onOpenName(item) }, onKeep = { onKeep(item) }, onDrop = { onDrop(item) })
            }
        }
        Text(
            stringResource(R.string.diary_review_places_hint),
            Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.s),
            style = MaterialTheme.typography.bodySmall,
            color = GroveTheme.colors.fgFaint,
        )
    }

    val notTold = view.notTold
    if (notTold is NotTold.Waiting || (notTold is NotTold.Items && notTold.items.isNotEmpty())) {
        DayHeader(stringResource(R.string.diary_review_not_told))
        when (notTold) {
            NotTold.Waiting -> Text(
                if (offline) stringResource(R.string.diary_review_not_told_offline, brain) else stringResource(R.string.diary_review_not_told_waiting),
                Modifier.padding(horizontal = Space.gutter),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            is NotTold.Items -> {
                Text(
                    stringResource(R.string.diary_review_not_told_intro),
                    Modifier.padding(horizontal = Space.gutter),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val byId = entries.associateBy { it.id }
                for ((_, source) in notTold.items) {
                    val start = source.startMs ?: continue
                    QuoteRow(
                        source = source,
                        icon = kindIcon(byId[source.entryId]?.kind ?: Kind.spoken),
                        day = GroveFormat.shortDate(Instant.ofEpochMilli(source.recordedAt).atZone(ZoneId.of(source.zone)).toLocalDate(), today, locale),
                        playing = playing == source.entryId to start,
                        onPlay = { onPlay(source.entryId, start, source.endMs) },
                        onOpen = { onOpenEntry(source.entryId, start) },
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(Space.l))
}

/** One telling: ▶ plays it in place (a typed one has nothing to play), its length or words, when, and Add. */
@Composable
private fun TellingCard(
    telling: Entry,
    today: LocalDate,
    note: TellingNote,
    brain: String,
    playing: Boolean,
    onPlay: () -> Unit,
    onAdd: () -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val shape = RoundedCornerShape(Radius.panel)
    val at = Instant.ofEpochMilli(telling.recordedAt).atZone(ZoneId.of(telling.zone))
    val day = GroveFormat.dayHeader(at.toLocalDate(), today, locale, stringResource(R.string.diary_today), stringResource(R.string.diary_yesterday))
    val whenText = day + " " + GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(context), locale)
    val spoken = telling.kind == Kind.spoken
    val title = if (spoken) {
        stringResource(R.string.diary_review_telling_duration, GroveFormat.duration(telling.totalDurationMs() ?: 0L))
    } else {
        val words = wordCount(telling.text.orEmpty())
        pluralStringResource(R.plurals.diary_review_telling_words, words, words)
    }
    val sub = when (note) {
        TellingNote.None -> whenText
        TellingNote.Transcribing -> stringResource(R.string.diary_review_telling_transcribing, whenText, brain)
        TellingNote.UploadsWhenBack -> stringResource(R.string.diary_review_telling_uploads, whenText, brain)
    }
    Row(
        Modifier
            .padding(horizontal = Space.gutter)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, shape)
            .border(Border.hairline, GroveTheme.colors.hairline, shape)
            .padding(Space.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        if (spoken) {
            InkCircleButton(
                if (playing) CoreR.drawable.ic_pause else CoreR.drawable.ic_play_arrow,
                stringResource(if (playing) R.string.diary_entry_pause else R.string.diary_entry_play),
                onClick = onPlay,
                size = 36.dp,
            )
        } else {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                Icon(painterResource(CoreR.drawable.ic_edit), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(Sizes.iconSmall))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        QuietButton(stringResource(R.string.diary_review_add), onClick = onAdd, icon = CoreR.drawable.ic_mic, ink = true)
    }
}

/**
 * The day marks (2A): Home's week-strip marks drawn large, a 52 dp frame per day, a tap solid
 * and a guess dashed; today's initial on the inversion plate, the [selected] one ringed.
 * Tapping a day with entries lists them under the legend.
 */
@Composable
private fun MoodDays(days: List<StripDay>, today: LocalDate, selected: LocalDate?, onSelect: (LocalDate) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val res = LocalResources.current
    val noEntries = stringResource(R.string.diary_week_no_entries)
    val noMood = stringResource(R.string.diary_week_no_mood)
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.m)) {
        for (day in days) {
            val description = GroveFormat.dayDescription(
                day,
                locale,
                entries = { n -> res.getQuantityString(R.plurals.diary_week_entries, n, n) },
                noEntries = noEntries,
                mood = { n -> res.getString(if (day.guess) R.string.diary_week_mood_guess else R.string.diary_week_mood, n, MoodSteps.MAX) },
                noMood = noMood,
            )
            val tappable = day.entries > 0
            val click = if (tappable) Modifier.clickable(role = Role.Tab, onClick = { onSelect(day.date) }) else Modifier
            Column(
                Modifier
                    .weight(1f)
                    .then(click)
                    .padding(vertical = Space.xs)
                    .clearAndSetSemantics {
                        contentDescription = description
                        if (tappable) this.selected = day.date == selected
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.height(52.dp), contentAlignment = Alignment.BottomCenter) {
                    if (day.entries > 0) MoodMark(day.scale, height = 52.dp, width = 10.dp, guess = day.guess)
                }
                val isToday = day.date == today
                val plate = when {
                    isToday -> Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(Radius.panel))
                    day.date == selected -> Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(Radius.panel))
                    else -> Modifier
                }
                Box(
                    Modifier.padding(top = 6.dp).widthIn(min = 28.dp).heightIn(min = 24.dp).then(plate),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        GroveFormat.weekdayInitial(day.date.dayOfWeek, locale),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (isToday) FontWeight.Medium else null, textAlign = TextAlign.Center),
                        color = if (isToday) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Text(
                    day.date.dayOfMonth.toString(),
                    Modifier.padding(top = 2.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = GroveTheme.colors.fgFaint,
                )
            }
        }
    }
}

/** What the marks mean: a tap, a guess, and "no mood" only when a day has entries without one. */
@Composable
private fun MoodLegend(noMood: Boolean) {
    FlowRow(
        Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.m),
        horizontalArrangement = Arrangement.spacedBy(Space.l, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        LegendItem(stringResource(R.string.diary_review_legend_tap)) { MoodMark(4) }
        LegendItem(stringResource(R.string.diary_review_legend_guess)) { MoodMark(4, guess = true) }
        if (noMood) LegendItem(stringResource(R.string.diary_review_legend_none)) { MoodMark(null) }
    }
}

@Composable
private fun LegendItem(text: String, mark: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        mark()
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One "came up more than once" row: kind icon, the name, "3 entries · Tue, Thu, Sat", and a chevron to its sheet. */
@Composable
private fun CameUpRow(item: NameItem, locale: Locale, readOnly: Boolean, onOpen: () -> Unit, onKeep: () -> Unit, onDrop: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = Space.gutter, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        Icon(painterResource(nameKindIcon(item.kind)), contentDescription = nameKindLabel(item.kind), tint = muted, modifier = Modifier.size(Sizes.iconSmall))
        Column(Modifier.weight(1f)) {
            ReviewChip(item, null, readOnly, onOpen, onKeep, onDrop)
            Text(
                pluralStringResource(R.plurals.diary_review_came_up_meta, item.entryIds.size, item.entryIds.size, ReviewText.daysLabel(item.days, locale)),
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }
        Icon(painterResource(CoreR.drawable.ic_chevron_right), contentDescription = null, tint = muted, modifier = Modifier.size(Sizes.iconSmall))
    }
}

/** [item] as a [NameChip]: ✓ and ✕ on a suggestion unless the book is [readOnly]. */
@Composable
private fun ReviewChip(item: NameItem, kind: Int?, readOnly: Boolean, onOpen: () -> Unit, onKeep: () -> Unit, onDrop: () -> Unit) {
    val suggested = item.state == NameState.Suggested
    val decides = suggested && !readOnly
    val name = ReviewText.isolate(item.shown)
    NameChip(
        text = item.shown,
        kind = kind,
        suggested = suggested,
        onClick = onOpen,
        onKeep = if (decides) onKeep else null,
        onDrop = if (decides) onDrop else null,
        keepLabel = stringResource(R.string.diary_review_keep_name, name),
        dropLabel = stringResource(R.string.diary_review_drop_name, name),
    )
}

/** One "not in your telling" quote: the day · where in the entry, the sentence, and ▶. Tapping it opens the entry there. */
@Composable
private fun QuoteRow(source: Source, icon: Int, day: String, playing: Boolean, onPlay: () -> Unit, onOpen: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.rowMin)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = Space.gutter, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = muted, modifier = Modifier.size(Sizes.iconSmall))
        Column(Modifier.weight(1f)) {
            Text(day + " · " + GroveFormat.duration(source.startMs ?: 0L), style = MaterialTheme.typography.bodySmall, color = muted)
            Text(
                source.text.orEmpty().trim(),
                Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
            )
        }
        PaperCircleButton(
            if (playing) CoreR.drawable.ic_pause else CoreR.drawable.ic_play_arrow,
            stringResource(if (playing) R.string.diary_entry_pause else R.string.diary_review_play_sentence),
            onClick = onPlay,
            size = 36.dp,
        )
    }
}
