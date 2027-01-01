package nixconf.grove.ui

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nixconf.core.R as CoreR
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.DayHeader
import nixconf.core.ui.EntryRow
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.MenuItem
import nixconf.core.ui.MetaSegment
import nixconf.core.ui.MoodSteps
import nixconf.core.ui.PaperButton
import nixconf.core.ui.PaperSnackbarHost
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.Sizes
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.core.ui.TopBarAction
import nixconf.grove.Banner as KeyBanner
import nixconf.grove.Entry
import nixconf.grove.GroveServices
import nixconf.grove.Kind
import nixconf.grove.R
import nixconf.grove.RecordTile
import nixconf.grove.RecordWidget
import nixconf.grove.ReviewWeek
import nixconf.grove.State
import nixconf.grove.Ulid
import nixconf.grove.recordedOn
import nixconf.grove.reviewWindow
import nixconf.grove.shownMood
import nixconf.grove.sync.MoodGuess
import nixconf.grove.totalDurationMs
import nixconf.grove.unreadableCount
import nixconf.grove.userMood

/**
 * Home A Journal (design system §7): "Grove" with Settings in the top bar; the key banner;
 * then the week strip and "This week · N entries" (which says dashed marks are guesses when
 * one shows) over the entries grouped by the day they
 * were recorded ([journalGroups]), or a status block when there's nothing to list (first run,
 * locked, failed). The Record + Write + Paper bar stays at the bottom whatever the list's
 * state: capture never needs the key. Paper entries (mockup A): under their written-on day,
 * in period groups ("~Spring 2019 · 3 entries"), or "Needs a date" at the top; today's "N
 * paper entries read in" row opens to list them with when each was written. The top bar
 * has Search (its own page) and, outside the weekly review's nudge window, the Review in its
 * overflow; inside the window a banner above the strip opens it ([reviewBanner]).
 */
@Composable
internal fun HomeScreen(
    app: GroveServices,
    lifecycle: Lifecycle,
    homeState: HomeLoadState,
    banner: KeyBanner?,
    snackbar: SnackbarHostState,
    onDismissKeyLost: () -> Unit,
    onOpenEntry: (String) -> Unit,
    onRecord: () -> Unit,
    onWrite: () -> Unit,
    onSettings: () -> Unit,
    onUnlock: () -> Unit,
    syncWaiting: Boolean = false,
    onSync: () -> Unit = {},
    onPaper: () -> Unit = {},
    paused: PausedHome? = null,
    onResumePaused: () -> Unit = {},
    reviewBanner: ReviewBanner? = null,
    onReview: () -> Unit = {},
    onSearch: () -> Unit = {},
) {
    val zone = remember { ZoneId.systemDefault() }
    val today = LocalDate.now(zone)
    val listed = (homeState as? HomeLoadState.Loaded)?.listed.orEmpty()
    // The paused entry has its own row (above), not a second one in the list.
    val visible = remember(listed, paused?.entryId) { listed.mapNotNull { it.entry }.filter { !it.hidden && it.id != paused?.entryId } }
    val days = remember(visible) { journalGroups(visible, today) }
    // The model's mood guesses for entries the user set no mood on: the week strip's first,
    // then the rest, each analysis opened once unless a sync pass rewrote it. Dropped when
    // the screen stops, read again on restart.
    var loaded by remember { mutableStateOf<Map<String, LoadedGuess>>(emptyMap()) }
    var restarts by remember { mutableIntStateOf(0) }
    val syncView by app.sync.view.collectAsState()
    LaunchedEffect(visible, syncView.lastSyncedAt, restarts) {
        val started = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        loadGuessBatches(app, guessBatches(visible, today), loaded, started) { batch ->
            withContext(Dispatchers.Main) { if (started()) loaded = loaded + batch }
        }
    }
    OnStopAndRestart(lifecycle, onStop = { loaded = emptyMap() }, onRestart = { restarts++ })
    val guesses = remember(loaded) { loaded.guessesOnly() }
    val week = remember(visible, today, guesses) { weekStrip(visible, today, zone, guesses) }
    // Up here, not in the list: it keeps its place while the list is briefly gone (reloading
    // after the screen was off) as well as under an entry and back (saved with the page).
    val listState = rememberLazyListState()
    val shownBanner = shownReviewBanner(reviewBanner, homeState, days.isNotEmpty())

    Screen(
        topBar = {
            TopBar(
                stringResource(R.string.diary_app_title),
                large = true,
                // Always reachable, whatever homeState is: Settings -> Export needs no key. The
                // cloud only while entries wait for an unreachable brain (design: "only when
                // something waits"); it opens Sync.
                actions = listOfNotNull(
                    if (syncWaiting) TopBarAction(CoreR.drawable.ic_cloud, stringResource(R.string.diary_sync_waiting_glyph), dot = true, onClick = onSync) else null,
                    TopBarAction(CoreR.drawable.ic_search, stringResource(R.string.diary_search), onClick = onSearch),
                    TopBarAction(CoreR.drawable.ic_tune, stringResource(R.string.diary_settings), onClick = onSettings),
                ),
                overflow = homeMenu(shownBanner).map { item ->
                    when (item) {
                        HomeMenu.WeeklyReview -> MenuItem(stringResource(R.string.diary_review_title), onClick = onReview)
                    }
                },
                overflowLabel = stringResource(R.string.diary_more_options),
            )
        },
        bottomBar = { RecordWriteBar(onRecord, onWrite, onPaper) },
        snackbarHost = { PaperSnackbarHost(snackbar) },
        scroll = false,
    ) {
        if (banner != null) {
            Banner(
                banner.message,
                Tone.Warning,
                Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.s),
                action = if (banner.showDismiss) stringResource(R.string.diary_key_lost_dismiss) else null,
                onAction = onDismissKeyLost,
            )
        }
        // Shown locked too (it needs no key): the paused entry can't be forgotten.
        if (paused != null) PausedRow(paused, onResumePaused)
        when (homeState) {
            HomeLoadState.Loading -> Centered { CircularProgressIndicator(color = GroveTheme.colors.accent) }
            is HomeLoadState.Locked -> Centered {
                StatusBlock(
                    icon = CoreR.drawable.ic_lock,
                    title = stringResource(R.string.diary_locked_message),
                    body = stringResource(R.string.diary_locked_body),
                ) {
                    InkButton(stringResource(R.string.diary_unlock_button), onClick = onUnlock)
                }
            }
            is HomeLoadState.Failed -> Centered {
                StatusBlock(
                    icon = CoreR.drawable.ic_warning,
                    title = stringResource(R.string.diary_load_failed),
                    body = stringResource(R.string.diary_load_failed_body),
                )
            }
            is HomeLoadState.Loaded -> {
                // R28: an unreadable entry must not just vanish off the list. unreadableCount
                // never counts a readable entry, hidden or not.
                val unreadable = unreadableCount(homeState.listed)
                if (days.isEmpty()) {
                    if (unreadable > 0) UnreadableBanner(unreadable)
                    Centered { FirstRun() }
                } else {
                    Journal(week, today, days, guesses, unreadable, shownBanner, onReview, onOpenEntry, listState, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun UnreadableBanner(count: Int) {
    Banner(
        pluralStringResource(R.plurals.diary_unreadable_entries, count, count),
        Tone.Warning,
        Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.s),
    )
}

/** The list: unreadable banner, week strip + caption, then each day's header and rows. */
@Composable
private fun Journal(
    week: List<StripDay>,
    today: LocalDate,
    days: List<JournalGroup>,
    guesses: Map<String, MoodGuess>,
    unreadable: Int,
    reviewBanner: ReviewBanner?,
    onReview: () -> Unit,
    onOpenEntry: (String) -> Unit,
    state: LazyListState,
    modifier: Modifier = Modifier,
) {
    val locale = LocalConfiguration.current.locales[0]
    val todayLabel = stringResource(R.string.diary_today)
    val yesterdayLabel = stringResource(R.string.diary_yesterday)
    val seasonName = seasonNames()
    // Today's "read in" row, open or not: kept while Home is on the stack.
    var readInOpen by rememberSaveable { mutableStateOf(false) }
    val count = week.sumOf { it.entries }
    LazyColumn(modifier.fillMaxWidth(), state = state) {
        if (unreadable > 0) item(key = "unreadable") { UnreadableBanner(unreadable) }
        if (reviewBanner != null) {
            item(key = "review") {
                Banner(
                    stringResource(R.string.diary_review_banner),
                    Tone.Info,
                    Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.s),
                    action = stringResource(if (reviewBanner.told) R.string.diary_review_banner_open else R.string.diary_review_banner_start),
                    onAction = onReview,
                    // ic_event once the Review's own screen adds it.
                    icon = CoreR.drawable.ic_calendar_today,
                )
            }
        }
        // Later: "A year ago today" below the strip.
        item(key = "week") {
            Column(Modifier.padding(top = Space.xs)) {
                HomeWeekStrip(week, today)
                Text(
                    pluralStringResource(
                        if (week.any { it.guess }) R.plurals.diary_this_week_guesses else R.plurals.diary_this_week,
                        count,
                        count,
                    ),
                    Modifier.fillMaxWidth().padding(top = 6.dp, start = Space.gutter, end = Space.gutter),
                    style = MaterialTheme.typography.labelMedium.copy(textAlign = TextAlign.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        for (group in days) {
            when (group) {
                is JournalGroup.Day -> {
                    item(key = group.key()) {
                        val header = GroveFormat.dayHeader(group.date, today, locale, todayLabel, yesterdayLabel)
                        // A day of guessed paper days only: "~14 Mar 2019", never a known day's header.
                        if (group.guessedOnly()) DayHeader("~$header", guess = 0..header.length) else DayHeader(header)
                    }
                    if (group.readInToday.isNotEmpty()) {
                        item(key = "readin:${group.date}") {
                            ReadInRow(group.readInToday.size, expanded = readInOpen, onClick = { readInOpen = !readInOpen })
                        }
                        if (readInOpen) {
                            items(group.readInToday, key = { "readin:${it.id}" }) { entry ->
                                JournalRow(entry, today, guesses[entry.id], inReadIn = true, onClick = { onOpenEntry(entry.id) })
                            }
                        }
                    }
                    items(group.entries, key = { it.id }) { entry -> JournalRow(entry, today, guesses[entry.id], onClick = { onOpenEntry(entry.id) }) }
                }
                is JournalGroup.Period -> {
                    item(key = group.key()) {
                        val label = GroveFormat.writtenOn(group.writtenOn, today, locale, seasonName)
                        val n = group.entries.size
                        val header = pluralStringResource(R.plurals.diary_period_header, n, label, n)
                        DayHeader(header, guess = GroveFormat.guessRange(header, label, group.writtenOn.guess))
                    }
                    items(group.entries, key = { "period:${it.id}" }) { entry -> JournalRow(entry, today, guesses[entry.id], onClick = { onOpenEntry(entry.id) }) }
                }
                is JournalGroup.NeedsDate -> {
                    item(key = group.key()) { DayHeader(stringResource(R.string.diary_needs_date_count, group.entries.size)) }
                    items(group.entries, key = { "needsdate:${it.id}" }) { entry -> JournalRow(entry, today, guesses[entry.id], onClick = { onOpenEntry(entry.id) }) }
                }
            }
        }
        item(key = "end") { Spacer(Modifier.height(Space.m)) }
    }
}

/**
 * One entry under its day (§5 `EntryRow`): the time, then the duration or "Interrupted" (an
 * interrupted entry was never finished, so it has no total), the mood words, and "about …"
 * when it's about another day; a typed entry's first line as the excerpt (D7: Home is only
 * shown unlocked, under FLAG_SECURE); the mood mark when there is a mood.
 *
 * A paper entry leads with "Paper", or with when it was written where its header doesn't say
 * so ([paperLead]: a guessed day, the read-in list), dashed when a guess; never the clock time
 * it was read in, which would pass for when it was written. Then its duration, "3 pages", "no
 * recording" (photos only) and its transcript's first line.
 */
@Composable
private fun JournalRow(entry: Entry, today: LocalDate, guess: MoodGuess?, onClick: () -> Unit, inReadIn: Boolean = false) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val paper = entry.kind == Kind.paper
    val lead = if (paper) paperLead(entry, inReadIn) else null
    val time = when {
        lead != null -> GroveFormat.writtenOn(lead, today, locale, seasonNames())
        paper && inReadIn -> stringResource(R.string.diary_needs_date)
        paper -> stringResource(R.string.diary_kind_paper)
        else -> {
            val at = Instant.ofEpochMilli(entry.recordedAt).atZone(ZoneId.of(entry.zone))
            GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(context), locale)
        }
    }
    val total = entry.totalDurationMs()
    val interrupted = stringResource(R.string.diary_entry_interrupted)
    val about = GroveFormat.about(entry.about, entry.recordedOn(), today, locale)?.let { stringResource(R.string.diary_about_meta, it) }
    val pages = entry.photos.size
    val pagesText = if (paper && pages > 0) pluralStringResource(R.plurals.diary_pages, pages, pages) else null
    val noRecording = stringResource(R.string.diary_no_recording)
    val meta = buildList {
        if (total != null) add(MetaSegment(GroveFormat.duration(total)))
        if (pagesText != null) add(MetaSegment(pagesText))
        if (entry.state == State.Interrupted) add(MetaSegment(interrupted, warning = true))
        if (paper && total == null && entry.state == State.Done) add(MetaSegment(noRecording, warning = true))
        entry.userMood?.words?.takeIf { it.isNotEmpty() }?.let { add(MetaSegment(it.joinToString(", "))) }
        if (about != null) add(MetaSegment(about))
    }
    val shown = shownMood(entry, guess)
    val scale = shown?.scale
    val guessed = shown?.guess == true
    EntryRow(
        icon = kindIcon(entry.kind),
        time = time,
        meta = meta,
        excerpt = if (entry.kind == Kind.spoken) null else excerptOf(entry.text),
        mood = scale,
        onClick = onClick,
        showMood = scale != null,
        moodGuess = guessed,
        iconDescription = kindLabel(entry.kind),
        moodDescription = scale?.let { stringResource(if (guessed) R.string.diary_week_mood_guess else R.string.diary_mood_of, it, MoodSteps.MAX) },
        timeGuess = lead?.guess == true,
    )
}

/**
 * Today's "5 paper entries read in" (mockup A Home): a compact row that opens (and closes)
 * the list of entries read in today but written another time, each with when it was written.
 */
@Composable
private fun ReadInRow(count: Int, expanded: Boolean, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val action = stringResource(if (expanded) R.string.diary_read_in_hide else R.string.diary_read_in_show)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.touch)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onClick)
            .padding(horizontal = Space.gutter, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        Icon(painterResource(CoreR.drawable.ic_stacks), contentDescription = null, tint = muted, modifier = Modifier.size(Sizes.iconSmall))
        Text(
            pluralStringResource(R.plurals.diary_paper_read_in, count, count),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = muted,
        )
        Icon(
            painterResource(if (expanded) CoreR.drawable.ic_expand_more else CoreR.drawable.ic_chevron_right),
            contentDescription = null,
            tint = muted,
            modifier = Modifier.size(Sizes.iconSmall),
        )
    }
}

/** A kind's icon: mic, pencil, or the page for paper. */
internal fun kindIcon(kind: Kind): Int = when (kind) {
    Kind.spoken -> CoreR.drawable.ic_mic
    Kind.typed -> CoreR.drawable.ic_edit
    Kind.paper -> CoreR.drawable.ic_description
}

@Composable
internal fun kindLabel(kind: Kind): String = when (kind) {
    Kind.spoken -> stringResource(R.string.diary_kind_spoken)
    Kind.typed -> stringResource(R.string.diary_kind_typed)
    Kind.paper -> stringResource(R.string.diary_kind_paper)
}

/** Record (ink, fills), Write and Paper (paper) on a hairline, always usable (§7 Home, mockup A). */
@Composable
private fun RecordWriteBar(onRecord: () -> Unit, onWrite: () -> Unit, onPaper: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = Border.hairline, color = GroveTheme.colors.hairline)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            InkButton(stringResource(R.string.diary_record_button), onClick = onRecord, modifier = Modifier.weight(1f), icon = CoreR.drawable.ic_mic, large = true)
            PaperButton(stringResource(R.string.diary_write), onClick = onWrite, icon = CoreR.drawable.ic_edit, large = true)
            PaperButton(stringResource(R.string.diary_paper), onClick = onPaper, icon = CoreR.drawable.ic_description, large = true)
        }
    }
}

/**
 * Home with no entries yet (first run): where else recording starts, with the system's own
 * "add" prompts for the Quick Settings tile (API 33+) and the widget (when the launcher can
 * pin one). These asks live here, not on the record screen, which only ever asks for the
 * microphone.
 */
@Composable
private fun FirstRun(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val tileLabel = stringResource(R.string.diary_tile_label)
    val widgets = remember { AppWidgetManager.getInstance(context).takeIf { it.isRequestPinAppWidgetSupported } }
    StatusBlock(
        icon = CoreR.drawable.ic_mic,
        title = stringResource(R.string.diary_empty_title),
        body = stringResource(R.string.diary_empty_body),
        modifier = modifier,
    ) {
        if (Build.VERSION.SDK_INT >= 33) {
            PaperButton(stringResource(R.string.diary_add_tile), icon = CoreR.drawable.ic_add, onClick = {
                context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(context, RecordTile::class.java),
                    tileLabel,
                    Icon.createWithResource(context, CoreR.drawable.ic_mic),
                    context.mainExecutor,
                ) { }
            })
        }
        if (widgets != null) {
            QuietButton(stringResource(R.string.diary_add_widget), onClick = {
                widgets.requestPinAppWidget(ComponentName(context, RecordWidget::class.java), null, null)
            })
        }
    }
}

/** Home's weekly review banner: [told] once the week under review has a telling (its action then reads Open, not Start). */
data class ReviewBanner(val told: Boolean)

/**
 * The banner on [today] inside the weekly nudge's window ([reviewWindow], whether or not weekly
 * nudges are on), for the week [ReviewWeek.range] picks from [entries]; null outside it.
 */
internal fun reviewBanner(entries: List<Entry>, today: LocalDate, weeklyDay: DayOfWeek): ReviewBanner? =
    if (!reviewWindow(today, weeklyDay)) null else ReviewBanner(told = ReviewWeek.tellings(entries, ReviewWeek.range(entries, today)).isNotEmpty())

/**
 * [banner] as Home draws it: above the week strip, so only while the journal shows (loaded,
 * with entries). Locked, loading, failed or empty, it isn't drawn, and the overflow has the
 * Review instead.
 */
internal fun shownReviewBanner(banner: ReviewBanner?, homeState: HomeLoadState, hasDays: Boolean): ReviewBanner? =
    banner?.takeIf { homeState is HomeLoadState.Loaded && hasDays }

/** Home's overflow items. */
internal enum class HomeMenu { WeeklyReview }

/** The Review opens at any time: from the overflow whenever the [shown] banner isn't there to open it. */
internal fun homeMenu(shown: ReviewBanner?): List<HomeMenu> = if (shown == null) listOf(HomeMenu.WeeklyReview) else emptyList()

/** The paused entry as Home shows it: [needsKey] when it needs the unlock first (paused by another process). */
data class PausedHome(val entryId: String, val durationMs: Long, val needsKey: Boolean, val pausedAt: Long?)

/**
 * The paused entry's row (A Home): an inked row (low surface, the ink rule on its start edge)
 * with the pause mark, "21:40 · 4:12 so far" over "Paused at 21:44", and its own Resume. One
 * that needs the unlock reads "A paused entry · From 21:40 · unlock first" with a locked
 * Resume (the record screen asks). Tapping anywhere on it resumes.
 */
@Composable
private fun PausedRow(paused: PausedHome, onResume: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    fun clock(ms: Long) = GroveFormat.time(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime(), GroveFormat.is24Hour(context), locale)
    val startedAt = Ulid.timeOf(paused.entryId)
    val timed = !paused.needsKey && paused.durationMs > 0
    val ink = GroveTheme.colors.accent
    val title = when {
        timed && startedAt != null -> clock(startedAt) + " · " + stringResource(R.string.diary_home_paused_so_far, GroveFormat.duration(paused.durationMs))
        timed -> stringResource(R.string.diary_home_paused_so_far, GroveFormat.duration(paused.durationMs))
        else -> stringResource(R.string.diary_home_paused_entry)
    }
    val supporting = when {
        timed -> paused.pausedAt?.let { stringResource(R.string.diary_paused_at, clock(it)) } ?: stringResource(R.string.diary_paused)
        startedAt != null -> stringResource(R.string.diary_home_paused_unlock_first, clock(startedAt))
        else -> stringResource(R.string.diary_home_paused_unlock_first_untimed)
    }
    val action = stringResource(R.string.diary_home_resume_paused)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = Space.s)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .drawBehind { drawRect(ink, size = Size(Border.statusRule.toPx(), size.height)) }
            .clickable(role = Role.Button, onClickLabel = action, onClick = onResume)
            .heightIn(min = Sizes.rowMin)
            .padding(horizontal = Space.gutter, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        Icon(painterResource(CoreR.drawable.ic_pause), contentDescription = null, tint = ink, modifier = Modifier.size(Sizes.iconSmall))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(supporting, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        // The chip is the row's action drawn small; the row already announces it.
        val shape = RoundedCornerShape(Radius.control)
        val chip = if (paused.needsKey) {
            Modifier.border(Border.hairline, GroveTheme.colors.hairline, shape)
        } else {
            Modifier.background(ink, shape)
        }
        val content = if (paused.needsKey) MaterialTheme.colorScheme.onSurface else GroveTheme.colors.onAccent
        Row(
            Modifier.height(32.dp).clip(shape).then(chip).padding(horizontal = 10.dp).clearAndSetSemantics { },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(painterResource(if (paused.needsKey) CoreR.drawable.ic_lock else CoreR.drawable.ic_mic), contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.diary_resume_action), style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
        }
    }
}

