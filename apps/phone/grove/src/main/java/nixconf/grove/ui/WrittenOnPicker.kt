package nixconf.grove.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import kotlin.math.abs
import kotlinx.coroutines.launch
import nixconf.core.ui.ChoiceChip
import nixconf.core.ui.GroveSwitch
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.GuessText
import nixconf.core.ui.NavIcon
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.TopBar
import nixconf.grove.Precision
import nixconf.grove.R
import nixconf.grove.Season
import nixconf.grove.WrittenOn
import nixconf.grove.WrittenOns
import nixconf.grove.fromDate
import nixconf.grove.notAfter
import nixconf.grove.withPrecision

/** How many years back the year wheel goes (decision.md leaves it to the builder): a lifetime of notebooks. */
private const val YEARS_BACK = 80

private val WheelItem = 40.dp
private const val WHEEL_ROWS = 5

/** The seasons in the order the season wheel lists them (a year's own order, winter last: it starts in December). */
private val SeasonOrder = listOf(Season.spring, Season.summer, Season.autumn, Season.winter)

/** Season names from strings.xml, for [GroveFormat.writtenOn]'s `seasonName`. */
@Composable
internal fun seasonNames(): (Season) -> String {
    val names = Season.entries.associateWith { s ->
        stringResource(
            when (s) {
                Season.spring -> R.string.diary_season_spring
                Season.summer -> R.string.diary_season_summer
                Season.autumn -> R.string.diary_season_autumn
                Season.winter -> R.string.diary_season_winter
            },
        )
    }
    return { names.getValue(it) }
}

/** [GroveFormat.writtenOn] in the UI locale with translated season names: "~Spring 2019". */
@Composable
internal fun writtenOnLabel(w: WrittenOn): String =
    GroveFormat.writtenOn(w, LocalDate.now(), LocalConfiguration.current.locales[0], seasonNames())

/**
 * "When was it written?" (mockup A, written-on step): the label as it will show ("~Spring
 * 2019", dashed when a guess) over its span and where it came from ("Same as the last page"),
 * the precision chips (Day / Month / Season / Year), the wheels for that precision, and the
 * guess switch. [leading] is the page's thumbnail beside the label (the paper loop). [bottom]
 * holds the screen's actions (Save, or "Save, next"); [hint] a line under the switch.
 */
@Composable
internal fun WrittenOnScreen(
    value: WrittenOn,
    onChange: (WrittenOn) -> Unit,
    onBack: () -> Unit,
    subtitle: String?,
    previous: WrittenOn?,
    bottom: @Composable () -> Unit,
    leading: @Composable (() -> Unit)? = null,
    hint: String? = null,
    banner: @Composable () -> Unit = {},
    enabled: Boolean = true,
) {
    val locale = LocalConfiguration.current.locales[0]
    val label = writtenOnLabel(value)
    val previousLabel = previous?.let { writtenOnLabel(it) }
    val from = when {
        previous == null -> null
        previous == value -> stringResource(R.string.diary_written_on_same)
        else -> stringResource(R.string.diary_written_on_changed, previousLabel.orEmpty())
    }
    val caption = listOfNotNull(GroveFormat.span(value, locale), from).joinToString(" · ").ifEmpty { null }
    // "changed from ~Spring 2019": the earlier guess dashed too, where it sits in the caption's end.
    val captionGuess = if (caption != null && from != null && previousLabel != null && previous != value) {
        GroveFormat.guessRange(from, previousLabel, previous?.guess == true)?.let { r ->
            val shift = caption.length - from.length
            r.first + shift..r.last + shift
        }
    } else {
        null
    }
    Screen(
        topBar = {
            TopBar(
                stringResource(R.string.diary_written_on_question),
                nav = NavIcon.Back,
                navLabel = stringResource(R.string.diary_back),
                onNav = onBack,
                subtitle = subtitle,
            )
        },
        bottomBar = bottom,
    ) {
        banner()
        Row(
            Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.xl),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            leading?.invoke()
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                GuessText(label, GroveFormat.guessRange(label, label, value.guess), style = MaterialTheme.typography.headlineSmall, maxLines = 1)
                if (caption != null) {
                    GuessText(caption, captionGuess, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
        PrecisionChips(value.precision, onPick = { onChange(value.withPrecision(it).notAfter(LocalDate.now())) })
        key(value.precision) {
            Wheels(value, onChange, enabled, Modifier.padding(top = Space.l, start = Space.gutter, end = Space.gutter))
        }
        HorizontalDivider(Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.m), color = GroveTheme.colors.hairline)
        val guessLabel = stringResource(R.string.diary_guess)
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = value.guess, enabled = enabled, role = Role.Switch, onValueChange = { onChange(value.copy(guess = it)) })
                .padding(horizontal = Space.gutter, vertical = Space.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.l),
        ) {
            Column(Modifier.weight(1f)) {
                Text(guessLabel, style = MaterialTheme.typography.bodyLarge)
                val example = GroveFormat.writtenOn(WrittenOns.season(2019, Season.spring, guess = true), LocalDate.now(), locale, seasonNames())
                Text(stringResource(R.string.diary_guess_hint, example), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GroveSwitch(value.guess, onCheckedChange = null, enabled = enabled)
        }
        if (hint != null) {
            Text(
                hint,
                Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.l),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PrecisionChips(selected: Precision, onPick: (Precision) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = Space.gutter),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        for (p in Precision.entries) {
            ChoiceChip(precisionLabel(p), selected = p == selected, onClick = { onPick(p) }, role = Role.RadioButton)
        }
    }
}

@Composable
private fun precisionLabel(p: Precision): String = stringResource(
    when (p) {
        Precision.day -> R.string.diary_precision_day
        Precision.month -> R.string.diary_precision_month
        Precision.season -> R.string.diary_precision_season
        Precision.year -> R.string.diary_precision_year
    },
)

/**
 * The wheels for [value]'s precision, side by side: day · month · year, month · year, season ·
 * year, or year. Nothing after today: the wheels stop at today's day, month, season and year,
 * and a pick that would still start later (another wheel moved) is brought back to today's.
 */
@Composable
private fun Wheels(value: WrittenOn, onPick: (WrittenOn) -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    val today = LocalDate.now()
    val thisYear = today.year
    val years = (thisYear - YEARS_BACK..thisYear).toList()
    val from = value.fromDate
    val guess = value.guess
    fun onChange(w: WrittenOn) = onPick(w.notAfter(today))
    fun yearIndex(y: Int) = (y - years.first()).coerceIn(0, years.size - 1)
    val allMonths = Month.entries.map { it.getDisplayName(TextStyle.SHORT, locale) }
    val yearLabels = years.map { it.toString() }
    val dayLabel = precisionLabel(Precision.day)
    val monthLabel = precisionLabel(Precision.month)
    val seasonLabel = precisionLabel(Precision.season)
    val yearLabel = precisionLabel(Precision.year)
    Box(modifier.fillMaxWidth().height(WheelItem * WHEEL_ROWS)) {
        // The selection band: hairlines above and below the middle row.
        Column(Modifier.fillMaxWidth().padding(top = WheelItem * (WHEEL_ROWS / 2))) {
            HorizontalDivider(color = GroveTheme.colors.hairlineStrong)
            Box(Modifier.height(WheelItem - 2.dp))
            HorizontalDivider(color = GroveTheme.colors.hairlineStrong)
        }
        Row(Modifier.fillMaxWidth()) {
            when (value.precision) {
                Precision.day -> {
                    val length = WrittenOns.daysOffered(from.year, from.monthValue, today)
                    key(length) {
                        Wheel((1..length).map { "$it" }, from.dayOfMonth - 1, dayLabel, Modifier.weight(1f), enabled) {
                            onChange(WrittenOns.dayIn(from.year, from.monthValue, it + 1, guess))
                        }
                    }
                    val months = allMonths.take(WrittenOns.monthsOffered(from.year, today))
                    key(months.size) {
                        Wheel(months, from.monthValue - 1, monthLabel, Modifier.weight(1f), enabled) {
                            onChange(WrittenOns.dayIn(from.year, it + 1, from.dayOfMonth, guess))
                        }
                    }
                    Wheel(yearLabels, yearIndex(from.year), yearLabel, Modifier.weight(1f), enabled) {
                        onChange(WrittenOns.dayIn(years[it], from.monthValue, from.dayOfMonth, guess))
                    }
                }
                Precision.month -> {
                    val months = allMonths.take(WrittenOns.monthsOffered(from.year, today))
                    key(months.size) {
                        Wheel(months, from.monthValue - 1, monthLabel, Modifier.weight(1f), enabled) { onChange(WrittenOns.month(from.year, it + 1, guess)) }
                    }
                    Wheel(yearLabels, yearIndex(from.year), yearLabel, Modifier.weight(1f), enabled) { onChange(WrittenOns.month(years[it], from.monthValue, guess)) }
                }
                Precision.season -> {
                    val (y, s) = WrittenOns.seasonOf(from)
                    val names = seasonNames()
                    // Seasons that have begun: this season-year's only up to today's; and no
                    // season-year after today's (in January, last winter's is the latest).
                    val seasons = SeasonOrder.take(WrittenOns.seasonsOffered(y, today).coerceAtLeast(1))
                    val seasonYears = years.filter { it <= WrittenOns.latestSeasonYear(today) }
                    key(seasons.size) {
                        Wheel(seasons.map(names), SeasonOrder.indexOf(s), seasonLabel, Modifier.weight(1f), enabled) {
                            onChange(WrittenOns.season(y, SeasonOrder[it], guess))
                        }
                    }
                    // A winter's year is "2019/20": the wheel says so while winter is picked.
                    key(s == Season.winter) {
                        Wheel(seasonYears.map { GroveFormat.seasonYear(it, s) }, (y - seasonYears.first()).coerceIn(0, seasonYears.size - 1), yearLabel, Modifier.weight(1f), enabled) {
                            onChange(WrittenOns.season(seasonYears[it], s, guess))
                        }
                    }
                }
                Precision.year -> Wheel(yearLabels, yearIndex(from.year), yearLabel, Modifier.weight(1f), enabled) { onChange(WrittenOns.year(years[it], guess)) }
            }
        }
    }
}

/**
 * One wheel: [items] in 40 dp rows, five showing, snapping to the middle one, which is
 * [selected]. Settling on another row, or tapping it, calls [onSelect] with its index. The
 * middle row is ink-dark and larger, its neighbours muted, the rest faint. TalkBack reads
 * "[label], [selected item]" and each row is a button.
 */
@Composable
private fun Wheel(items: List<String>, selected: Int, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onSelect: (Int) -> Unit) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = selected.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
    val scope = rememberCoroutineScope()
    val fling = rememberSnapFlingBehavior(state)
    // The latest of both: a settle reports against what is on screen now, not when it began.
    val select by rememberUpdatedState(onSelect)
    val current by rememberUpdatedState(selected)
    LaunchedEffect(state.isScrollInProgress) {
        if (state.isScrollInProgress) return@LaunchedEffect
        val middle = middleIndex(state) ?: return@LaunchedEffect
        if (middle != current) select(middle)
    }
    // Kept in step when [selected] changes from outside (a clamped day, another wheel).
    LaunchedEffect(selected) {
        if (!state.isScrollInProgress && middleIndex(state) != selected && selected in items.indices) state.scrollToItem(selected)
    }
    val middle = middleIndex(state) ?: selected
    val described = "$label, ${items.getOrNull(selected).orEmpty()}"
    LazyColumn(
        modifier.height(WheelItem * WHEEL_ROWS).semantics { contentDescription = described },
        state = state,
        flingBehavior = fling,
        userScrollEnabled = enabled,
        contentPadding = PaddingValues(vertical = WheelItem * (WHEEL_ROWS / 2)),
    ) {
        itemsIndexed(items) { i, text ->
            val distance = abs(i - middle)
            Text(
                text,
                Modifier
                    .fillMaxWidth()
                    .height(WheelItem)
                    .clickable(enabled = enabled, role = Role.Button) { scope.launch { state.animateScrollToItem(i) } }
                    .semantics { if (i == selected) stateDescription = text }
                    .padding(top = if (distance == 0) 8.dp else 10.dp),
                style = MaterialTheme.typography.bodyLarge.copy(
                    textAlign = TextAlign.Center,
                    fontSize = if (distance == 0) 18.sp else 16.sp,
                    fontWeight = if (distance == 0) FontWeight.Medium else FontWeight.Normal,
                ),
                color = when (distance) {
                    0 -> MaterialTheme.colorScheme.onSurface
                    1 -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> GroveTheme.colors.fgFaint
                },
                maxLines = 1,
            )
        }
    }
}

/** The row nearest the middle of [state]'s viewport, or null before the first layout. */
private fun middleIndex(state: LazyListState): Int? {
    val info = state.layoutInfo
    val centre = (info.viewportStartOffset + info.viewportEndOffset) / 2
    return info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - centre) }?.index
}
