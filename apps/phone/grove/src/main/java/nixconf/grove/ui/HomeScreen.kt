package nixconf.grove.ui

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import nixconf.core.R as CoreR
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.DayHeader
import nixconf.core.ui.EntryRow
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.MetaSegment
import nixconf.core.ui.MoodSteps
import nixconf.core.ui.PaperButton
import nixconf.core.ui.PaperSnackbarHost
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.core.ui.TopBarAction
import nixconf.grove.Banner as KeyBanner
import nixconf.grove.Entry
import nixconf.grove.Kind
import nixconf.grove.R
import nixconf.grove.RecordTile
import nixconf.grove.RecordWidget
import nixconf.grove.State
import nixconf.grove.recordedOn
import nixconf.grove.totalDurationMs
import nixconf.grove.unreadableCount

/**
 * Home A Journal (design system §7): "Grove" with Settings in the top bar; the key banner;
 * then the week strip and "This week · N entries" over the entries grouped by the day they
 * were recorded ([journalGroups]), or a status block when there's nothing to list (first run,
 * locked, failed). The Record + Write bar stays at the bottom whatever the list's state:
 * capture never needs the key. Search joins the top bar with D3 (nothing to search yet).
 */
@Composable
internal fun HomeScreen(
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
) {
    val zone = remember { ZoneId.systemDefault() }
    val today = LocalDate.now(zone)
    val listed = (homeState as? HomeLoadState.Loaded)?.listed.orEmpty()
    val visible = remember(listed) { listed.mapNotNull { it.entry }.filter { !it.hidden } }
    val days = remember(visible) { journalGroups(visible, today) }
    val week = remember(visible, today) { weekStrip(visible, today, zone) }
    // Up here, not in the list: it keeps its place while the list is briefly gone (reloading
    // after the screen was off) as well as under an entry and back (saved with the page).
    val listState = rememberLazyListState()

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
                    TopBarAction(CoreR.drawable.ic_tune, stringResource(R.string.diary_settings), onClick = onSettings),
                ),
            )
        },
        bottomBar = { RecordWriteBar(onRecord, onWrite) },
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
                    Journal(week, today, days, unreadable, onOpenEntry, listState, Modifier.weight(1f))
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
    unreadable: Int,
    onOpenEntry: (String) -> Unit,
    state: LazyListState,
    modifier: Modifier = Modifier,
) {
    val locale = LocalConfiguration.current.locales[0]
    val todayLabel = stringResource(R.string.diary_today)
    val yesterdayLabel = stringResource(R.string.diary_yesterday)
    val needsDateLabel = stringResource(R.string.diary_needs_date)
    val count = week.sumOf { it.entries }
    LazyColumn(modifier.fillMaxWidth(), state = state) {
        if (unreadable > 0) item(key = "unreadable") { UnreadableBanner(unreadable) }
        // Later (D2/D3): the weekly-review banner above the strip, "A year ago today" below it.
        item(key = "week") {
            Column(Modifier.padding(top = Space.xs)) {
                HomeWeekStrip(week, today)
                Text(
                    pluralStringResource(R.plurals.diary_this_week, count, count),
                    Modifier.fillMaxWidth().padding(top = 6.dp, start = Space.gutter, end = Space.gutter),
                    style = MaterialTheme.typography.labelMedium.copy(textAlign = TextAlign.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        for (group in days) {
            when (group) {
                is JournalGroup.Day -> {
                    item(key = "day:${group.date}") { DayHeader(GroveFormat.dayHeader(group.date, today, locale, todayLabel, yesterdayLabel)) }
                    if (group.readInToday.isNotEmpty()) {
                        item(key = "readin:${group.date}") {
                            val n = group.readInToday.size
                            Text(
                                pluralStringResource(R.plurals.diary_paper_read_in, n, n),
                                Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.xs),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(group.entries, key = { it.id }) { entry -> JournalRow(entry, today, onClick = { onOpenEntry(entry.id) }) }
                }
                is JournalGroup.Period -> {
                    item(key = "period:${group.writtenOn.from}:${group.writtenOn.to}") { DayHeader(GroveFormat.writtenOn(group.writtenOn, today, locale)) }
                    items(group.entries, key = { "period:${it.id}" }) { entry -> JournalRow(entry, today, onClick = { onOpenEntry(entry.id) }) }
                }
                is JournalGroup.NeedsDate -> {
                    item(key = "needsdate") { DayHeader(needsDateLabel) }
                    items(group.entries, key = { "needsdate:${it.id}" }) { entry -> JournalRow(entry, today, onClick = { onOpenEntry(entry.id) }) }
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
 */
@Composable
private fun JournalRow(entry: Entry, today: LocalDate, onClick: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val at = Instant.ofEpochMilli(entry.recordedAt).atZone(ZoneId.of(entry.zone))
    val time = GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(context), locale)
    val total = entry.totalDurationMs()
    val interrupted = stringResource(R.string.diary_entry_interrupted)
    val about = GroveFormat.about(entry.about, entry.recordedOn(), today, locale)?.let { stringResource(R.string.diary_about_meta, it) }
    val meta = buildList {
        if (total != null) add(MetaSegment(GroveFormat.duration(total)))
        if (entry.state == State.Interrupted) add(MetaSegment(interrupted, warning = true))
        entry.mood?.words?.takeIf { it.isNotEmpty() }?.let { add(MetaSegment(it.joinToString(", "))) }
        if (about != null) add(MetaSegment(about))
    }
    val scale = entry.mood?.scale
    EntryRow(
        icon = if (entry.kind == Kind.typed) CoreR.drawable.ic_edit else CoreR.drawable.ic_mic,
        time = time,
        meta = meta,
        excerpt = if (entry.kind == Kind.typed) excerptOf(entry.text) else null,
        mood = scale,
        onClick = onClick,
        showMood = scale != null,
        iconDescription = kindLabel(entry.kind),
        moodDescription = scale?.let { stringResource(R.string.diary_mood_of, it, MoodSteps.MAX) },
    )
}

@Composable
private fun kindLabel(kind: Kind): String = when (kind) {
    Kind.spoken, Kind.paper -> stringResource(R.string.diary_kind_spoken)
    Kind.typed -> stringResource(R.string.diary_kind_typed)
}

/** Record (ink, fills) and Write (paper) on a hairline, always usable (§7 Home). */
@Composable
private fun RecordWriteBar(onRecord: () -> Unit, onWrite: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = Border.hairline, color = GroveTheme.colors.hairline)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            InkButton(stringResource(R.string.diary_record_button), onClick = onRecord, modifier = Modifier.weight(1f), icon = CoreR.drawable.ic_mic, large = true)
            PaperButton(stringResource(R.string.diary_write), onClick = onWrite, icon = CoreR.drawable.ic_edit, large = true)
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
