package nixconf.grove.ui

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nixconf.core.R as CoreR
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.ChoiceChip
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.MoodMark
import nixconf.core.ui.MoodSteps
import nixconf.core.ui.NameChip
import nixconf.core.ui.PaperButton
import nixconf.core.ui.PaperSnackbarHost
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.Sizes
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.Tooltip
import nixconf.core.ui.nameChipLabel
import nixconf.core.ui.showPaper
import nixconf.grove.Codec
import nixconf.grove.DateFilter
import nixconf.grove.DiaryLog
import nixconf.grove.Entry
import nixconf.grove.GroupHit
import nixconf.grove.GroveServices
import nixconf.grove.HitGroup
import nixconf.grove.Kind
import nixconf.grove.Mood
import nixconf.grove.NameBook
import nixconf.grove.NameFold
import nixconf.grove.R
import nixconf.grove.SearchFilters
import nixconf.grove.SearchModel
import nixconf.grove.State
import nixconf.grove.Ulid
import nixconf.grove.needsUnlock
import nixconf.grove.shownMood
import nixconf.grove.sync.Analysis
import nixconf.grove.sync.MoodGuess
import nixconf.grove.sync.SearchOutcome
import nixconf.grove.sync.Transcript
import nixconf.grove.totalDurationMs
import nixconf.grove.userMood
import nixconf.grove.wordCount

// Search (4A: its own screen; 5B: hits by entry). The words go to the brain, which answers
// sentences; the phone groups them by entry, adds its typed entries' own, and holds to the
// filters. A person or place alone is answered from the phone's caches. Everything decrypted
// lives in memory ([SearchSession], this screen) and goes when the activity stops.

/**
 * The Search page: ← and the field, the filter chips, then what [session] holds. A search runs
 * on the keyboard's Search and on every filter change, never per keystroke. A hit's sentence
 * opens its entry there ([onOpenEntry] with its start), the group's header at the top; ▶ plays
 * the sentence in place. [onSync] is "Open Sync" when no brain is paired.
 */
@Composable
internal fun SearchScreen(
    app: GroveServices,
    session: SearchSession,
    lifecycle: Lifecycle,
    globalReload: Int,
    onBack: () -> Unit,
    onOpenEntry: (id: String, atMs: Long?) -> Unit,
    onSync: () -> Unit,
    onRequestUnlock: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val syncView by app.sync.view.collectAsState()
    val started = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }

    var load by remember { mutableStateOf<HomeLoadState>(HomeLoadState.Loading) }
    LaunchedEffect(globalReload) {
        val result = loadEntries(app)
        if (started()) load = result
    }
    val entries = remember(load) { (load as? HomeLoadState.Loaded)?.listed?.mapNotNull { it.entry } }

    // The open filter sheet ("person" or "place") and the keep/drop book it lists from.
    var sheet by remember { mutableStateOf<String?>(null) }
    var book by remember { mutableStateOf<NameBook?>(null) }
    val playback = remember { SentencePlayback(app) }

    fun locked() {
        load = HomeLoadState.Locked(null)
        sheet = null
    }
    val runner = remember(scope, session) {
        SearchRunner(scope, session) { e ->
            // Only a lock gets here: the caches stopped opening.
            DiaryLog.w("search: ${e.javaClass.simpleName}")
            if (needsUnlock(e)) locked()
        }
    }

    DisposableEffect(Unit) { onDispose { playback.release() } }
    OnStopAndRestart(lifecycle, onStop = {
        playback.release()
        runner.cancel()
        load = HomeLoadState.Loading
        sheet = null
        book = null
    })

    val playing by playback.playing.collectAsState()
    val playError by playback.error.collectAsState()
    val playFailed = stringResource(R.string.diary_play_failed)
    LaunchedEffect(playError) {
        val err = playError ?: return@LaunchedEffect
        if (needsUnlock(err)) onRequestUnlock() else snackbar.showPaper(playFailed)
    }

    fun search() {
        val all = entries ?: return
        val q = session.query.trim()
        val f = session.filters
        runner.search(q, f) { runSearch(app, session, scope, q, f, all, LocalDate.now()) }
    }

    fun filter(f: SearchFilters) {
        session.filters = f
        search()
    }

    // The sheet lists from every cached analysis and the book: read once it opens.
    LaunchedEffect(sheet, entries) {
        val all = entries ?: return@LaunchedEffect
        if (sheet == null) return@LaunchedEffect
        try {
            ensureAnalyses(app, session, scope, all)
            if (book == null) book = withContext(Dispatchers.IO) { readBook(app) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiaryLog.w("search names: ${e.javaClass.simpleName}")
            if (needsUnlock(e)) locked()
        }
    }

    when (load) {
        is HomeLoadState.Locked -> StatusPage(onBack, stringResource(R.string.diary_search)) {
            StatusBlock(
                icon = CoreR.drawable.ic_lock,
                title = stringResource(R.string.diary_locked_message),
                body = stringResource(R.string.diary_locked_body),
            ) {
                InkButton(stringResource(R.string.diary_unlock_button), onClick = onRequestUnlock)
            }
        }
        is HomeLoadState.Failed -> StatusPage(onBack, stringResource(R.string.diary_search)) {
            StatusBlock(icon = CoreR.drawable.ic_warning, title = stringResource(R.string.diary_load_failed))
        }
        HomeLoadState.Loading -> StatusPage(onBack, stringResource(R.string.diary_search)) {
            CircularProgressIndicator(color = GroveTheme.colors.accent)
        }
        is HomeLoadState.Loaded -> {
            val all = entries.orEmpty()
            val byId = remember(all) { all.associateBy { it.id } }
            SearchPage(
                query = session.query,
                asked = session.asked,
                filters = session.filters,
                // An entry hidden since (from its own screen) leaves the results.
                state = session.state.visible(byId),
                guesses = session.guesses,
                brain = syncView.pairing?.label.orEmpty(),
                playing = playing,
                snackbar = snackbar,
                autoFocus = session.state == SearchState.Idle && session.query.isEmpty(),
                onBack = onBack,
                onQuery = { session.query = it },
                onSearch = ::search,
                onClear = {
                    session.query = ""
                    search()
                },
                onFilter = ::filter,
                onOpenSheet = { sheet = it },
                onOpenEntry = onOpenEntry,
                onPlay = { id, hit ->
                    val start = hit.startMs
                    if (start != null) {
                        if (playing == id to start) playback.release() else playback.play(id, start, hit.endMs)
                    }
                },
                onSync = onSync,
            )
            val kind = sheet
            if (kind != null) {
                val analyses = session.analyses
                val selected = if (kind == "person") session.filters.person else session.filters.place
                val filters = session.filters
                val today = LocalDate.now()
                // The names and every pick's count, once per sheet and off the main thread.
                val sheetData by produceState<Pair<List<FilterName>, Map<String?, Int>>?>(null, kind, analyses, book, all, filters, selected, today) {
                    val b = book
                    value = if (analyses == null || b == null) {
                        null
                    } else {
                        withContext(Dispatchers.Default) {
                            val names = filterNames(kind, analyses.values, b)
                            names to filterSheetCounts(kind, names, selected, filters, all, analyses, today)
                        }
                    }
                }
                val counts = sheetData?.second.orEmpty()
                FilterSheet(
                    kind = kind,
                    names = sheetData?.first,
                    selected = selected,
                    count = { name -> counts[name] ?: 0 },
                    onApply = { name ->
                        sheet = null
                        filter(if (kind == "person") session.filters.copy(person = name) else session.filters.copy(place = name))
                    },
                    onDismiss = { sheet = null },
                )
            }
        }
    }
}

/** [this] without the groups of entries since hidden or gone from the phone. */
private fun SearchState.visible(entries: Map<String, Entry>): SearchState {
    if (this !is SearchState.Results) return this
    val kept = groups.filter { entries[it.entry.id]?.hidden == false }
    return when {
        kept.size == groups.size -> this
        kept.isEmpty() -> SearchState.Empty(wordsOnly)
        else -> copy(groups = kept)
    }
}

/**
 * One search ([SearchRunner] shows Searching meanwhile). Words go to the brain (off the main
 * thread) and the typed entries are searched here; a person or place alone is answered from
 * the caches. Throws only when a cache needs the unlock.
 */
private suspend fun runSearch(
    app: GroveServices,
    session: SearchSession,
    scope: CoroutineScope,
    q: String,
    f: SearchFilters,
    entries: List<Entry>,
    today: LocalDate,
): SearchResult {
    if (q.isBlank()) {
        val analyses = ensureAnalyses(app, session, scope, entries)
        val named = namedEntries(f, entries, analyses, today).map { it.id }
        val (transcripts, etags) = withContext(Dispatchers.IO) { readTranscripts(app, named) }
        val guesses = analyses.mapNotNull { (id, a) -> a.moodGuess?.let { id to it } }.toMap()
        val local = SearchModel.filterOnly(f, entries, analyses, transcripts, etags, today, guesses)
        return SearchResult(searchState(q, f, null, local), guesses.filterKeys { it in named })
    }
    val outcome = withContext(Dispatchers.IO) { app.sync.search(q, SearchModel.serverFilters(f, today)) }
    if (outcome !is SearchOutcome.Answered) return SearchResult(searchState(q, f, outcome, emptyList()), emptyMap())
    val hits = outcome.response.hits + SearchModel.typedHits(q, entries)
    val byId = entries.associateBy { it.id }
    // Only an entry without the user's own mood shows (or is filtered by) a guess.
    val untapped = hits.map { it.entryId }.distinct().filter { id -> byId[id]?.let { it.userMood == null } == true }
    val guesses = loadGuesses(app, untapped)
    DiaryLog.i("search: ${hits.size} hits, semantic ${outcome.response.semantic}")
    return SearchResult(searchState(q, f, outcome, SearchModel.group(hits, byId, f, today, guesses)), guesses)
}

/**
 * Every cached analysis of [entries] ([SearchSession.analysisLoader]: one pass at a time, in
 * [scope], off the main thread, going on from where a lock stopped the last). Throws on a lock.
 */
private suspend fun ensureAnalyses(app: GroveServices, session: SearchSession, scope: CoroutineScope, entries: List<Entry>): Map<String, Analysis> {
    session.analyses?.let { return it }
    val ids = entries.filter { !it.hidden && it.kind != Kind.typed }.map { it.id }
    // Asked for only once one needs opening; a lock on it ends the pass like any lock.
    val privateKey by lazy { app.keys.privateKey() }
    val read = session.analysisLoader.load(scope, ids) { id ->
        if (app.sync.analyses.stamp(id) == 0L) null else app.sync.analysis(id, privateKey)
    }
    session.analyses = read
    return read
}

/** The cached transcripts of [ids] and the ETags they were cached under. Throws on a lock. */
private fun readTranscripts(app: GroveServices, ids: List<String>): Pair<Map<String, Transcript>, Map<String, String?>> {
    if (ids.isEmpty()) return emptyMap<String, Transcript>() to emptyMap()
    val privateKey = app.keys.privateKey()
    val transcripts = HashMap<String, Transcript>()
    val etags = HashMap<String, String?>()
    for (id in ids) {
        etags[id] = app.sync.entrySync(id)?.cachedEtag
        app.sync.transcript(id, privateKey)?.let { transcripts[id] = it }
    }
    return transcripts to etags
}

/** The keep/drop book; an unreadable one lists as empty (this sheet never writes it). Throws on a lock. */
private fun readBook(app: GroveServices): NameBook = try {
    app.names.load(app.keys.privateKey())
} catch (e: Exception) {
    if (needsUnlock(e)) throw e
    DiaryLog.w("names unreadable: ${e.javaClass.simpleName}")
    NameBook()
}

/** What the page shows, with no services: the screen wires it, the previews fill it. */
@Composable
private fun SearchPage(
    query: String,
    asked: String,
    filters: SearchFilters,
    state: SearchState,
    guesses: Map<String, MoodGuess>,
    brain: String,
    playing: Pair<String, Long>?,
    snackbar: SnackbarHostState,
    autoFocus: Boolean,
    onBack: () -> Unit,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    onClear: () -> Unit,
    onFilter: (SearchFilters) -> Unit,
    onOpenSheet: (String) -> Unit,
    onOpenEntry: (id: String, atMs: Long?) -> Unit,
    onPlay: (id: String, hit: GroupHit) -> Unit,
    onSync: () -> Unit,
) {
    Screen(
        topBar = {
            Column {
                SearchHead(query, autoFocus, onBack, onQuery, onSearch, onClear)
                FilterChips(filters, onFilter, onOpenSheet)
            }
        },
        snackbarHost = { PaperSnackbarHost(snackbar) },
        scroll = false,
    ) {
        val wordsOnly = (state as? SearchState.Results)?.wordsOnly == true || (state as? SearchState.Empty)?.wordsOnly == true
        if (wordsOnly) {
            Banner(
                stringResource(R.string.diary_search_words_only, brain),
                Tone.Warning,
                Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.s),
            )
        }
        when (state) {
            SearchState.Idle -> Unit
            SearchState.Searching -> Centered { CircularProgressIndicator(color = GroveTheme.colors.accent) }
            is SearchState.Results -> Results(state.groups, asked, guesses, playing, onOpenEntry, onPlay)
            is SearchState.Empty -> Centered {
                StatusBlock(
                    icon = CoreR.drawable.ic_search,
                    title = stringResource(R.string.diary_search_empty_title),
                    body = stringResource(R.string.diary_search_empty_body),
                )
            }
            SearchState.Offline -> Centered {
                StatusBlock(
                    icon = CoreR.drawable.ic_cloud_off,
                    title = stringResource(R.string.diary_search_offline_title, brain),
                    body = stringResource(R.string.diary_search_offline_body, brain),
                ) {
                    PaperButton(stringResource(R.string.diary_search_try_again), onClick = onSearch)
                }
            }
            SearchState.NotPaired -> Centered {
                StatusBlock(
                    icon = CoreR.drawable.ic_cloud_off,
                    title = stringResource(R.string.diary_search_not_paired_title),
                    body = stringResource(R.string.diary_search_not_paired_body),
                ) {
                    InkButton(stringResource(R.string.diary_search_open_sync), onClick = onSync)
                }
            }
        }
    }
}

/** ← and the field: 🔍, the query in its own direction, ✕ to clear it. Search on the keyboard runs it. */
@Composable
private fun SearchHead(query: String, autoFocus: Boolean, onBack: () -> Unit, onQuery: (String) -> Unit, onSearch: () -> Unit, onClear: () -> Unit) {
    val back = stringResource(R.string.diary_back)
    val placeholder = stringResource(R.string.diary_search_placeholder)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (autoFocus) focus.requestFocus() }
    Row(
        Modifier.fillMaxWidth().padding(start = Space.xs, end = Space.gutter, top = Space.s, bottom = Space.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Tooltip(back) { IconButton(onClick = onBack) { Icon(painterResource(CoreR.drawable.ic_arrow_back), contentDescription = back) } }
        val shape = RoundedCornerShape(Radius.control)
        Row(
            Modifier
                .weight(1f)
                .height(Sizes.touch)
                .border(if (focused) Border.focus else Border.hairline, if (focused) GroveTheme.colors.accent else GroveTheme.colors.hairlineStrong, shape)
                .padding(start = Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(CoreR.drawable.ic_search), contentDescription = null, tint = muted, modifier = Modifier.size(Sizes.iconSmall))
            Box(Modifier.weight(1f).padding(horizontal = Space.s), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = muted, maxLines = 1)
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
                    cursorBrush = SolidColor(GroveTheme.colors.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .onFocusChanged { focused = it.isFocused }
                        .semantics { contentDescription = placeholder },
                )
            }
            if (query.isNotEmpty()) {
                val clear = stringResource(R.string.diary_search_clear)
                Tooltip(clear) {
                    IconButton(onClick = onClear) {
                        Icon(painterResource(CoreR.drawable.ic_close), contentDescription = clear, tint = muted, modifier = Modifier.size(Sizes.iconSmall))
                    }
                }
            } else {
                Spacer(Modifier.size(Space.m))
            }
        }
    }
}

/** The filter chips, in a row that scrolls sideways: when, place, person, kind, mood. */
@Composable
private fun FilterChips(filters: SearchFilters, onFilter: (SearchFilters) -> Unit, onOpenSheet: (String) -> Unit) {
    var menu by remember { mutableStateOf<String?>(null) }
    val dismiss = { menu = null }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.gutter),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            FilterChip(
                label = dateLabel(filters.date),
                icon = CoreR.drawable.ic_calendar_today,
                set = filters.date != DateFilter.Any,
                onOpen = { menu = "date" },
                onRemove = { onFilter(filters.copy(date = DateFilter.Any)) },
            )
            FilterMenu(menu == "date", dismiss) {
                for (d in DateFilter.entries) {
                    FilterMenuItem(dateLabel(d), selected = filters.date == d) {
                        dismiss()
                        if (d != filters.date) onFilter(filters.copy(date = d))
                    }
                }
            }
        }
        FilterChip(
            label = filters.place ?: stringResource(R.string.diary_search_place),
            icon = CoreR.drawable.ic_place,
            set = filters.place != null,
            onOpen = { onOpenSheet("place") },
            onRemove = { onFilter(filters.copy(place = null)) },
        )
        FilterChip(
            label = filters.person ?: stringResource(R.string.diary_search_person),
            icon = CoreR.drawable.ic_person,
            set = filters.person != null,
            onOpen = { onOpenSheet("person") },
            onRemove = { onFilter(filters.copy(person = null)) },
        )
        Box {
            val kind = filters.kind
            FilterChip(
                label = kind?.let { kindLabel(it) } ?: stringResource(R.string.diary_search_kind),
                icon = kind?.let { kindIcon(it) } ?: CoreR.drawable.ic_label,
                set = kind != null,
                onOpen = { menu = "kind" },
                onRemove = { onFilter(filters.copy(kind = null)) },
            )
            FilterMenu(menu == "kind", dismiss) {
                for (k in Kind.entries) {
                    FilterMenuItem(kindLabel(k), selected = kind == k, icon = { KindIcon(k) }) {
                        dismiss()
                        if (k != kind) onFilter(filters.copy(kind = k))
                    }
                }
            }
        }
        Box {
            val mood = filters.mood
            FilterChip(
                label = mood?.let { stringResource(R.string.diary_mood_of, it, MoodSteps.MAX) } ?: stringResource(R.string.diary_search_mood),
                icon = null,
                leading = mood?.let { { MoodMark(it, height = FILTER_CHIP_ICON) } },
                set = mood != null,
                onOpen = { menu = "mood" },
                onRemove = { onFilter(filters.copy(mood = null)) },
            )
            FilterMenu(menu == "mood", dismiss) {
                for (n in 1..MoodSteps.MAX) {
                    FilterMenuItem(stringResource(R.string.diary_mood_of, n, MoodSteps.MAX), selected = mood == n, icon = { MoodMark(n, height = Sizes.iconSmall) }) {
                        dismiss()
                        if (n != mood) onFilter(filters.copy(mood = n))
                    }
                }
            }
        }
    }
}

@Composable
private fun dateLabel(d: DateFilter): String = stringResource(
    when (d) {
        DateFilter.Any -> R.string.diary_search_any_time
        DateFilter.Week -> R.string.diary_search_last_7_days
        DateFilter.Month -> R.string.diary_search_last_30_days
        DateFilter.Year -> R.string.diary_search_last_12_months
    },
)

@Composable
private fun KindIcon(kind: Kind) =
    Icon(painterResource(kindIcon(kind)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(Sizes.iconSmall))

/** The kit's chip (core Chips.kt): 36 high, 18 dp icons, padded 10 after an icon, 14 without. */
private val FILTER_CHIP_HEIGHT = 36.dp
private val FILTER_CHIP_ICON = 18.dp
private val FILTER_CHIP_GAP = 6.dp

/**
 * A filter chip: hairline with ⌄ while unset; set, the inversion plate with its value in its
 * own direction and a ✕ that removes it. Tapping the chip opens its menu or sheet.
 */
@Composable
private fun FilterChip(
    label: String,
    icon: Int?,
    set: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(Radius.control)
    val plate = if (set) {
        Modifier.background(MaterialTheme.colorScheme.secondaryContainer, shape)
    } else {
        Modifier.border(Border.hairline, GroveTheme.colors.hairline, shape)
    }
    val content = if (set) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .minimumInteractiveComponentSize()
            .height(FILTER_CHIP_HEIGHT)
            .clip(shape)
            .then(plate)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = if (icon != null || leading != null) 10.dp else 14.dp, end = if (set) Space.xxs else Space.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FILTER_CHIP_GAP),
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = content, modifier = Modifier.size(FILTER_CHIP_ICON))
        leading?.invoke()
        Text(
            if (set) nameChipLabel(label) else label,
            style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content),
            color = content,
            maxLines = 1,
        )
        if (set) {
            val remove = stringResource(R.string.diary_search_remove_filter, ReviewText.isolate(label))
            Box(
                Modifier
                    .size(Space.xxl)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onRemove)
                    .semantics { contentDescription = remove },
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(CoreR.drawable.ic_close), contentDescription = null, tint = content, modifier = Modifier.size(FILTER_CHIP_ICON))
            }
        } else {
            Icon(painterResource(CoreR.drawable.ic_expand_more), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(FILTER_CHIP_ICON))
        }
    }
}

/** A chip's small menu, paper like the top bar's overflow. */
@Composable
private fun FilterMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(Radius.panel),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(Border.hairline, GroveTheme.colors.hairlineStrong),
    ) { content() }
}

@Composable
private fun FilterMenuItem(text: String, selected: Boolean, icon: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, style = MaterialTheme.typography.bodyLarge) },
        leadingIcon = icon,
        trailingIcon = if (selected) {
            { Icon(painterResource(CoreR.drawable.ic_check), contentDescription = null, modifier = Modifier.size(Sizes.iconSmall)) }
        } else {
            null
        },
        onClick = onClick,
        modifier = Modifier.semantics { this.selected = selected },
    )
}

/** The count, then each entry's group (5B): its header, then its sentences. */
@Composable
private fun Results(
    groups: List<HitGroup>,
    asked: String,
    guesses: Map<String, MoodGuess>,
    playing: Pair<String, Long>?,
    onOpenEntry: (id: String, atMs: Long?) -> Unit,
    onPlay: (id: String, hit: GroupHit) -> Unit,
) {
    val sentences = SearchModel.sentenceCount(groups)
    val count = stringResource(
        R.string.diary_search_count,
        pluralStringResource(R.plurals.diary_search_sentences, sentences, sentences),
        pluralStringResource(R.plurals.diary_week_entries, groups.size, groups.size),
    )
    val mark = SpanStyle(color = GroveTheme.colors.accent, fontWeight = FontWeight.SemiBold)
    LazyColumn(Modifier.fillMaxWidth()) {
        item(key = "count") {
            Text(
                count,
                Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.s),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        itemsIndexed(groups, key = { _, g -> g.entry.id }) { i, group ->
            Column {
                if (i > 0) {
                    HorizontalDivider(
                        Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.s),
                        thickness = Border.hairline,
                        color = GroveTheme.colors.hairlineSoft,
                    )
                }
                GroupHeader(group.entry, guesses[group.entry.id], onOpen = { onOpenEntry(group.entry.id, null) })
                Column(Modifier.padding(horizontal = Space.s)) {
                    for (hit in group.hits) {
                        val at = hit.startMs
                        HitLine(
                            hit = hit,
                            text = highlighted(hit.text.trim(), asked, mark),
                            playing = at != null && playing == group.entry.id to at,
                            onOpen = { onOpenEntry(group.entry.id, at) },
                            onPlay = { onPlay(group.entry.id, hit) },
                        )
                    }
                }
            }
        }
        item(key = "end") { Spacer(Modifier.height(Space.l)) }
    }
}

/** [text] with [q]'s words in the search-match style ([matchRanges]). */
private fun highlighted(text: String, q: String, style: SpanStyle): AnnotatedString = buildAnnotatedString {
    append(text)
    for (r in matchRanges(text, q)) addStyle(style, r.first, r.last + 1)
}

/** "Tue 22 Dec · 21:40 · 3:05" (or "· 64 words"), the entry's mood mark (dashed for a guess), and a chevron: opens the entry at the top. */
@Composable
private fun GroupHeader(entry: Entry, guess: MoodGuess?, onOpen: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val at = Instant.ofEpochMilli(entry.recordedAt).atZone(ZoneId.of(entry.zone))
    val day = GroveFormat.shortDate(at.toLocalDate(), LocalDate.now(), locale)
    val length = if (entry.kind == Kind.typed) {
        wordCount(entry.text.orEmpty()).let { pluralStringResource(R.plurals.diary_search_words, it, it) }
    } else {
        entry.totalDurationMs()?.let(GroveFormat::duration)
    }
    val rest = listOfNotNull(GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(context), locale), length).joinToString(" · ", prefix = " · ")
    val title = MaterialTheme.typography.titleMedium
    val shown = shownMood(entry, guess)
    val openLabel = stringResource(R.string.diary_search_open_entry)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = openLabel, onClick = onOpen)
            .padding(start = Space.gutter, end = Space.xs, top = Space.m, bottom = Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Text(
            buildAnnotatedString {
                withStyle(title.toSpanStyle()) { append(day) }
                withStyle(SpanStyle(color = muted)) { append(rest) }
            },
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
        )
        MoodMark(shown?.scale, guess = shown?.guess == true)
        Box(Modifier.size(Sizes.touch), contentAlignment = Alignment.Center) {
            Icon(painterResource(CoreR.drawable.ic_chevron_right), contentDescription = null, tint = muted, modifier = Modifier.size(Sizes.iconSmall))
        }
    }
}

/** A hit line is core's TranscriptLine with a ▶: its padding, gap and time column (no tokens for these). */
private val TRANSCRIPT_LINE_PAD = 6.dp
private val TRANSCRIPT_LINE_GAP = 10.dp
private val TRANSCRIPT_TIME_MIN = 30.dp

/**
 * One hit: where it starts, the sentence in its own direction with the query's words marked,
 * "≈ close in meaning" when only its meaning matched, and ▶ to hear it here (none for typed
 * text, which has no times). Tapping the line opens the entry at the sentence.
 */
@Composable
private fun HitLine(hit: GroupHit, text: AnnotatedString, playing: Boolean, onOpen: () -> Unit, onPlay: () -> Unit) {
    val shape = RoundedCornerShape(Radius.control)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (playing) GroveTheme.colors.tint10 else MaterialTheme.colorScheme.surface)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = Space.s, top = TRANSCRIPT_LINE_PAD, bottom = TRANSCRIPT_LINE_PAD),
        horizontalArrangement = Arrangement.spacedBy(TRANSCRIPT_LINE_GAP),
    ) {
        Text(
            hit.startMs?.let(GroveFormat::duration).orEmpty(),
            Modifier.widthIn(min = TRANSCRIPT_TIME_MIN).padding(top = Space.xs),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (playing) FontWeight.Medium else null),
            color = if (playing) GroveTheme.colors.accent else GroveTheme.colors.fgFaint,
            maxLines = 1,
        )
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content))
            if (hit.meaningOnly) {
                Text(stringResource(R.string.diary_search_meaning), Modifier.padding(top = Space.xxs), style = MaterialTheme.typography.labelSmall, color = muted)
            }
        }
        if (hit.startMs != null) {
            val label = stringResource(if (playing) R.string.diary_entry_pause else R.string.diary_review_play_sentence)
            IconButton(onClick = onPlay, modifier = Modifier.semantics { contentDescription = label }) {
                Icon(
                    painterResource(if (playing) CoreR.drawable.ic_pause else CoreR.drawable.ic_play_arrow),
                    contentDescription = null,
                    tint = if (playing) GroveTheme.colors.accent else muted,
                    modifier = Modifier.size(Sizes.iconSmall),
                )
            }
        } else {
            Spacer(Modifier.size(Sizes.touch))
        }
    }
}

/**
 * The Person or Place sheet: the names kept in a review (solid) and still suggested (dashed),
 * from the cached analyses; tapping one picks it, tapping it again unpicks it. Clear removes
 * the filter; "Show N entries" applies the pick, N counted on the phone ([count]). [names] is
 * null while they are read.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(
    kind: String,
    names: List<FilterName>?,
    selected: String?,
    count: (String?) -> Int,
    onApply: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        scrimColor = MaterialTheme.colorScheme.scrim,
        tonalElevation = 0.dp,
    ) {
        FilterSheetBody(kind, names, selected, count, onApply)
    }
}

@Composable
private fun FilterSheetBody(kind: String, names: List<FilterName>?, selected: String?, count: (String?) -> Int, onApply: (String?) -> Unit) {
    var pick by remember(kind, selected) { mutableStateOf(selected) }
    val picked = pick?.let(NameFold::fold)
    Column(Modifier.fillMaxWidth().padding(bottom = Space.l)) {
        Text(nameKindLabel(kind), Modifier.padding(horizontal = Space.gutter, vertical = Space.xs), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.diary_search_sheet_body),
            Modifier.padding(horizontal = Space.gutter),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (names == null) {
            Box(Modifier.fillMaxWidth().padding(Space.xl), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = GroveTheme.colors.accent)
            }
        } else {
            FlowRow(Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                for (name in names) {
                    if (NameFold.fold(name.name) == picked) {
                        ChoiceChip(nameChipLabel(name.name), selected = true, onClick = { pick = null })
                    } else {
                        NameChip(
                            text = name.name,
                            kind = null,
                            suggested = !name.kept,
                            onClick = { pick = name.name },
                            onKeep = null,
                            onDrop = null,
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.xl),
            horizontalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            QuietButton(stringResource(R.string.diary_search_sheet_clear), onClick = { onApply(null) }, modifier = Modifier.weight(1f))
            val n = if (names == null) 0 else count(pick)
            InkButton(
                pluralStringResource(R.plurals.diary_search_show_entries, n, n),
                onClick = { onApply(pick) },
                modifier = Modifier.weight(2f),
                large = true,
            )
        }
    }
}

// Previews (Android Studio): the page's states, both directions, with the design page's
// made-up entries. Nothing here ships in a screen.

@Preview(name = "light", widthDp = 390, heightDp = 844, showBackground = true)
@Preview(name = "dark", widthDp = 390, heightDp = 844, showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
private annotation class SearchPreviews

private class Directions : PreviewParameterProvider<LayoutDirection> {
    override val values = sequenceOf(LayoutDirection.Ltr, LayoutDirection.Rtl)
}

private val previewZone = ZoneId.of("Africa/Cairo")

private fun previewEntry(day: LocalDate, hour: Int, minute: Int, kind: Kind, durationMs: Long = 0, scale: Int? = null, text: String? = null): Entry {
    val at = day.atTime(hour, minute).atZone(previewZone).toInstant().toEpochMilli()
    return Entry(
        id = Ulid.next(at),
        recordedAt = at,
        zone = previewZone.id,
        kind = kind,
        codec = if (kind == Kind.typed) null else Codec.opus,
        durationMs = durationMs,
        mood = scale?.let { Mood(it) },
        text = text,
        state = State.Done,
    )
}

private val previewToday = LocalDate.now()
private val previewE2 = previewEntry(previewToday.minusDays(5), 21, 40, Kind.spoken, durationMs = 185_000)
private val previewE1 = previewEntry(previewToday.minusDays(6), 8, 12, Kind.spoken, durationMs = 108_000, scale = 3)
private val previewE5 = previewEntry(previewToday.minusDays(1), 18, 5, Kind.typed, scale = 3, text = "Signed nothing yet. لسه بفكر في الشقة.")
private val previewGroups = listOf(
    HitGroup(
        previewE2,
        listOf(
            GroupHit(0, 0, 13_000, "روحت أشوف الشقة اللي في الكوربة مع نور.", meaningOnly = false),
            GroupHit(1, 14_000, 30_000, "The light in the living room is amazing in the afternoon.", meaningOnly = true),
        ),
    ),
    HitGroup(previewE1, listOf(GroupHit(2, 21_000, 29_000, "نور قالت إن الشقة اللي في الكوربة لسه فاضية، but the rent is a bit high.", meaningOnly = false))),
    HitGroup(previewE5, listOf(GroupHit(0, null, null, "Signed nothing yet. لسه بفكر في الشقة.", meaningOnly = false))),
)

@Composable
private fun PreviewPage(direction: LayoutDirection, state: SearchState, filters: SearchFilters = SearchFilters()) {
    GroveTheme {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            Surface {
                SearchPage(
                    query = "الشقة",
                    asked = "الشقة",
                    filters = filters,
                    state = state,
                    guesses = mapOf(previewE2.id to MoodGuess(2, listOf("tired"))),
                    brain = "peacelily",
                    playing = previewE2.id to 0L,
                    snackbar = remember { SnackbarHostState() },
                    autoFocus = false,
                    onBack = {},
                    onQuery = {},
                    onSearch = {},
                    onClear = {},
                    onFilter = {},
                    onOpenSheet = {},
                    onOpenEntry = { _, _ -> },
                    onPlay = { _, _ -> },
                    onSync = {},
                )
            }
        }
    }
}

@SearchPreviews
@Composable
private fun ResultsPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) =
    PreviewPage(dir, SearchState.Results(previewGroups, wordsOnly = false), SearchFilters(person = "تيتا", date = DateFilter.Month))

@SearchPreviews
@Composable
private fun WordsOnlyPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) =
    PreviewPage(dir, SearchState.Results(previewGroups.map { g -> g.copy(hits = g.hits.filterNot { it.meaningOnly }) }, wordsOnly = true))

@SearchPreviews
@Composable
private fun OfflinePreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = PreviewPage(dir, SearchState.Offline)

@SearchPreviews
@Composable
private fun NotPairedPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = PreviewPage(dir, SearchState.NotPaired)

@SearchPreviews
@Composable
private fun EmptyPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = PreviewPage(dir, SearchState.Empty(wordsOnly = false))

@SearchPreviews
@Composable
private fun SearchingPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = PreviewPage(dir, SearchState.Searching)

@SearchPreviews
@Composable
private fun FilterSheetPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) {
    GroveTheme {
        CompositionLocalProvider(LocalLayoutDirection provides dir) {
            Surface {
                FilterSheetBody(
                    kind = "person",
                    names = listOf(FilterName("نور", true), FilterName("تيتا", true), FilterName("كريم", true), FilterName("Omar", false)),
                    selected = "تيتا",
                    count = { 1 },
                    onApply = {},
                )
            }
        }
    }
}
