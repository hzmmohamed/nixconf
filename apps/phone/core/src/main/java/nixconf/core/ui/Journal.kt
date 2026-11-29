package nixconf.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

// Home's journal pieces (§5): the week strip, day headers and entry rows. Plain values in,
// no diary types: the app maps its entries onto these.

/**
 * One day of [WeekStrip]. [initial] is the weekday's narrow name ("T"); [mood] the day's
 * mean (1–5) or null; [hasEntries] draws the "no mood" dot when [mood] is null (nothing for
 * an empty day); [guess] draws [mood] as a model's dashed guess; [description] is the one
 * announcement for the day ("Thursday, 2 entries, mood 3 of 5").
 */
@Immutable
data class WeekDay(
    val initial: String,
    val mood: Int?,
    val hasEntries: Boolean,
    val isToday: Boolean,
    val description: String,
    val guess: Boolean = false,
)

/**
 * The week strip (§5 `WeekStrip`): seven columns, each a mood mark (24 dp) over the weekday
 * initial; today's initial on a 28 × 24 inversion plate. One semantics node per day.
 */
@Composable
fun WeekStrip(days: List<WeekDay>, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = Space.m)) {
        for (day in days) {
            Column(
                Modifier.weight(1f).clearAndSetSemantics { contentDescription = day.description },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(width = 10.dp, height = 28.dp), contentAlignment = Alignment.BottomCenter) {
                    if (day.mood != null || day.hasEntries) {
                        MoodMark(day.mood, guess = day.guess, height = 24.dp, width = 6.dp)
                    }
                }
                val plate = if (day.isToday) {
                    Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(Radius.panel))
                } else {
                    Modifier
                }
                Box(
                    Modifier.padding(top = 6.dp).widthIn(min = 28.dp).heightIn(min = 24.dp).then(plate),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        day.initial,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (day.isToday) FontWeight.Medium else null,
                            textAlign = TextAlign.Center,
                        ),
                        color = if (day.isToday) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** A day group's header (§5 `DayHeader`): "Today", "Thu 26 Nov", "12 Mar 2025"; `label` in fgMuted. */
@Composable
fun DayHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.sectionAbove, bottom = Space.sectionBelow)
            .semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** One "· …" segment after an entry's time: a duration, "Interrupted" ([warning]), "38 words", "about Tue". */
@Immutable
data class MetaSegment(val text: String, val warning: Boolean = false)

/**
 * One diary entry in a list (§5 `EntryRow`): the kind [icon] (20 dp, fgMuted), [time] and the
 * [meta] segments (`bodySmall` fgMuted, a [MetaSegment.warning] one in `warning`), an optional
 * one-line [excerpt] whose direction follows its own text, and the trailing mood mark
 * ([mood]; the "no mood" dot when null, nothing when [showMood] is false). The whole row is
 * one click target, read as one: [iconDescription] ("Spoken") and [moodDescription] ("Mood 3
 * of 5") say what the icon and the mark show.
 */
@Composable
fun EntryRow(
    icon: Int,
    time: String,
    meta: List<MetaSegment>,
    excerpt: String?,
    mood: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showMood: Boolean = true,
    moodGuess: Boolean = false,
    iconDescription: String? = null,
    moodDescription: String? = null,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val warning = GroveTheme.colors.warning
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.rowMin)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.gutter, vertical = Space.m),
        horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        Box(Modifier.padding(top = Space.xxs).size(Sizes.icon), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = iconDescription, tint = muted, modifier = Modifier.size(Sizes.iconSmall))
        }
        Column(Modifier.weight(1f)) {
            val line = buildAnnotatedString {
                append(time)
                if (meta.isNotEmpty()) {
                    withStyle(MaterialTheme.typography.bodyMedium.toSpanStyle().copy(color = muted)) {
                        for (segment in meta) {
                            append(" · ")
                            if (segment.warning) withStyle(SpanStyle(color = warning)) { append(segment.text) } else append(segment.text)
                        }
                    }
                }
            }
            Text(line, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!excerpt.isNullOrEmpty()) {
                Text(
                    excerpt,
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showMood) {
            val described = if (moodDescription != null) Modifier.semantics { contentDescription = moodDescription } else Modifier
            Box(Modifier.padding(top = Space.xxs).then(described)) { MoodMark(mood, guess = moodGuess) }
        }
    }
}
