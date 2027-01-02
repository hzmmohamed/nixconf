package nixconf.grove.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import nixconf.core.R as CoreR
import nixconf.core.ui.Border
import nixconf.core.ui.GroveSwitch
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.PaperButton
import nixconf.core.ui.Radius
import nixconf.core.ui.Sizes
import nixconf.core.ui.Space
import nixconf.core.ui.TranscriptLine
import nixconf.grove.NameItem
import nixconf.grove.NameState
import nixconf.grove.R
import nixconf.grove.Source

/**
 * A name's sheet (3A, "Tap a name"): its kind, the name and how it stands, then each entry it
 * came up in, with that sentence playing in place ([onPlay]); a place's "Want to go back"; Drop
 * and Keep. [readOnly] (the book wouldn't open) leaves out everything that would change it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NameSheet(
    item: NameItem,
    wantToReturn: Boolean,
    readOnly: Boolean,
    playing: Pair<String, Long>?,
    onPlay: (Source) -> Unit,
    onWantToReturn: (Boolean) -> Unit,
    onKeep: () -> Unit,
    onDrop: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        scrimColor = MaterialTheme.colorScheme.scrim,
        tonalElevation = 0.dp,
    ) {
        val locale = LocalConfiguration.current.locales[0]
        val context = LocalContext.current
        val today = LocalDate.now()
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = Space.l)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.m),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.m),
            ) {
                Icon(painterResource(nameKindIcon(item.kind)), contentDescription = null, tint = muted)
                Column(Modifier.weight(1f)) {
                    Text(item.shown, style = MaterialTheme.typography.titleLarge.copy(textDirection = TextDirection.Content))
                    val kind = nameKindLabel(item.kind)
                    Text(
                        if (item.state == NameState.Kept) {
                            stringResource(R.string.diary_review_sheet_kept, kind)
                        } else {
                            pluralStringResource(R.plurals.diary_review_sheet_suggested, item.entryIds.size, kind, item.entryIds.size)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                    )
                }
            }
            for (source in item.sources) {
                val shape = RoundedCornerShape(Radius.panel)
                Column(
                    Modifier
                        .padding(horizontal = Space.gutter, vertical = Space.xs)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, shape)
                        .border(Border.hairline, GroveTheme.colors.hairline, shape)
                        .padding(horizontal = Space.xs, vertical = Space.s),
                ) {
                    Text(
                        sourceWhen(source, today, locale, GroveFormat.is24Hour(context)),
                        Modifier.padding(horizontal = Space.s),
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                    )
                    val start = source.startMs
                    if (source.text != null && start != null) {
                        TranscriptLine(
                            time = GroveFormat.duration(start),
                            text = source.text.trim(),
                            playing = playing == source.entryId to start,
                            onClick = { onPlay(source) },
                        )
                    } else {
                        // Which sentence it was can't be told (the entry was transcribed again): the name alone.
                        Text(
                            item.shown,
                            Modifier.padding(horizontal = Space.s, vertical = 6.dp),
                            style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                        )
                    }
                }
            }
            if (item.kind == "place" && !readOnly) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = Sizes.rowMin)
                        .toggleable(value = wantToReturn, role = Role.Switch, onValueChange = onWantToReturn)
                        .padding(horizontal = Space.gutter, vertical = Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.m),
                ) {
                    Icon(painterResource(CoreR.drawable.ic_flag), contentDescription = null, tint = muted)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.diary_review_want_to_return), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(R.string.diary_review_want_to_return_body), style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                    GroveSwitch(wantToReturn, onCheckedChange = null)
                }
            }
            if (!readOnly) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s),
                    horizontalArrangement = Arrangement.spacedBy(Space.m),
                ) {
                    PaperButton(stringResource(R.string.diary_review_drop), onClick = onDrop, modifier = Modifier.weight(1f), icon = CoreR.drawable.ic_close, large = true)
                    InkButton(stringResource(R.string.diary_review_keep), onClick = onKeep, modifier = Modifier.weight(1f), icon = CoreR.drawable.ic_check, large = true)
                }
            }
        }
    }
}

/** "Fri 25 Dec · 07:30": the day and time of the entry [source] is in. */
internal fun sourceWhen(source: Source, today: LocalDate, locale: Locale, is24Hour: Boolean): String {
    val at = Instant.ofEpochMilli(source.recordedAt).atZone(ZoneId.of(source.zone))
    return GroveFormat.shortDate(at.toLocalDate(), today, locale) + " · " + GroveFormat.time(at.toLocalTime(), is24Hour, locale)
}

/** A name kind's icon: person, place, event, or the label for a theme (and anything else). */
internal fun nameKindIcon(kind: String): Int = when (kind) {
    "person" -> CoreR.drawable.ic_person
    "place" -> CoreR.drawable.ic_place
    "event" -> CoreR.drawable.ic_event
    else -> CoreR.drawable.ic_label
}

@Composable
internal fun nameKindLabel(kind: String): String = when (kind) {
    "person" -> stringResource(R.string.diary_review_kind_person)
    "place" -> stringResource(R.string.diary_review_kind_place)
    "event" -> stringResource(R.string.diary_review_kind_event)
    else -> stringResource(R.string.diary_review_kind_theme)
}
