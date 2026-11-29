package nixconf.grove.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import nixconf.core.ui.AddChip
import nixconf.core.ui.Border
import nixconf.core.ui.ChoiceChip
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.MoodScale
import nixconf.core.ui.MoodSteps
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.Space
import nixconf.grove.AboutChoice
import nixconf.grove.MoodWordList
import nixconf.grove.R
import nixconf.grove.WrapUp
import nixconf.core.R as CoreR

// The parts of the wrap-up sheet (Wrap-up A): "How do you feel?" (scale and words) and "About
// when?". RecordActivity puts them under "Saved · m:ss"; the Entry screen's Edit (phase 4)
// shows the same parts in a card.

/** Keeps a [WrapUp] across rotation and process death as plain values (no Parcelable). */
val WrapUpSaver: Saver<WrapUp, Any> = Saver(
    save = { w ->
        val about = when (val a = w.about) {
            AboutChoice.Today -> "today"
            AboutChoice.Yesterday -> "yesterday"
            is AboutChoice.Day -> a.date.toString()
        }
        arrayListOf(w.scale ?: 0, ArrayList(w.words), about)
    },
    restore = { saved ->
        val (scale, words, about) = saved as List<*>
        WrapUp(
            scale = (scale as Int).takeIf { it in MoodSteps.range },
            words = (words as List<*>).filterIsInstance<String>(),
            about = when (about) {
                "today" -> AboutChoice.Today
                "yesterday" -> AboutChoice.Yesterday
                else -> AboutChoice.Day(LocalDate.parse(about as String))
            },
        )
    },
)

/**
 * "How do you feel?" + "Optional", the [MoodScale] (D2) and the word chips ([words], the
 * user's list, plus any of [value]'s own words no longer in it), then "+ Add": an inline field
 * whose word [onAddWord] stores in the list (returning it cleaned, or null if blank) and
 * which is then selected.
 */
@Composable
fun MoodAndWords(value: WrapUp, words: List<String>, onChange: (WrapUp) -> Unit, onAddWord: (String) -> String?, modifier: Modifier = Modifier) {
    val resources = LocalResources.current
    val offered = MoodWordList.offered(words, value.words)
    Column(modifier) {
        Text(stringResource(R.string.diary_mood_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.diary_optional),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = Space.m),
        )
        MoodScale(
            selected = value.scale,
            onSelect = { onChange(value.tapScale(it)) },
            lowLabel = stringResource(R.string.diary_mood_low),
            highLabel = stringResource(R.string.diary_mood_high),
            describe = { resources.getString(R.string.diary_mood_of, it, MoodSteps.MAX) },
        )
        var adding by rememberSaveable { mutableStateOf(false) }
        // No vertical spacing: each chip's 48 dp target already leaves 12 dp between rows.
        FlowRow(Modifier.padding(top = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            for (word in offered) {
                ChoiceChip(text = word, selected = word in value.words, onClick = { onChange(value.toggleWord(word, offered)) })
            }
            if (adding) {
                AddWordField(
                    onDone = { typed ->
                        adding = false
                        val word = onAddWord(typed)
                        if (word != null && word !in value.words) onChange(value.toggleWord(word, words + word))
                    },
                    onCancel = { adding = false },
                )
            } else {
                AddChip(stringResource(R.string.diary_mood_add_word), onClick = { adding = true })
            }
        }
    }
}

/** The Add chip opened up: a chip-sized field (hairline, ink caret) and a check to keep the word. */
@Composable
private fun AddWordField(onDone: (String) -> Unit, onCancel: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val label = stringResource(R.string.diary_mood_new_word)
    Row(
        Modifier.minimumInteractiveComponentSize().height(36.dp)
            .border(Border.focus, GroveTheme.colors.accent, RoundedCornerShape(Radius.control))
            .padding(start = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.widthIn(min = 72.dp, max = 180.dp), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) Text(label, style = MaterialTheme.typography.labelLarge, color = GroveTheme.colors.fgFaint)
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.labelLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(GroveTheme.colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (text.isBlank()) onCancel() else onDone(text) }),
                modifier = Modifier.focusRequester(focus).semantics { contentDescription = label },
            )
        }
        IconButton(onClick = { if (text.isBlank()) onCancel() else onDone(text) }, modifier = Modifier.size(36.dp)) {
            Icon(
                painterResource(CoreR.drawable.ic_check),
                contentDescription = stringResource(R.string.diary_mood_add_word_done),
                tint = GroveTheme.colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * "About when?": Today (preselected, stores nothing), Yesterday, and Pick a date, which opens
 * the M3 date picker (days up to [today]) and then shows the picked day on its chip.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutWhen(value: AboutChoice, today: LocalDate, onChange: (AboutChoice) -> Unit, modifier: Modifier = Modifier) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    Column(modifier) {
        Text(
            stringResource(R.string.diary_about_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(bottom = Space.m),
        )
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            ChoiceChip(
                stringResource(R.string.diary_about_today),
                selected = value == AboutChoice.Today,
                onClick = { onChange(AboutChoice.Today) },
                role = Role.RadioButton,
            )
            ChoiceChip(
                stringResource(R.string.diary_about_yesterday),
                selected = value == AboutChoice.Yesterday,
                onClick = { onChange(AboutChoice.Yesterday) },
                role = Role.RadioButton,
            )
            val day = value as? AboutChoice.Day
            ChoiceChip(
                day?.let { GroveFormat.shortDate(it.date, today, locale) } ?: stringResource(R.string.diary_about_pick_date),
                selected = day != null,
                onClick = { picking = true },
                role = Role.RadioButton,
                leading = { Icon(painterResource(CoreR.drawable.ic_calendar_today), contentDescription = null, modifier = Modifier.size(18.dp)) },
            )
        }
    }
    if (picking) {
        val todayMs = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val initial = (value as? AboutChoice.Day)?.date?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli() ?: todayMs
        val state = rememberDatePickerState(
            initialSelectedDateMillis = initial,
            yearRange = (today.year - 50)..today.year,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayMs
                override fun isSelectableYear(year: Int) = year <= today.year
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                InkButton(stringResource(R.string.diary_ok), onClick = {
                    picking = false
                    state.selectedDateMillis?.let { ms ->
                        val date = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                        onChange(
                            when (date) {
                                today -> AboutChoice.Today
                                today.minusDays(1) -> AboutChoice.Yesterday
                                else -> AboutChoice.Day(date)
                            },
                        )
                    }
                })
            },
            dismissButton = { QuietButton(stringResource(R.string.diary_cancel), onClick = { picking = false }) },
            shape = RoundedCornerShape(Radius.panel),
            tonalElevation = 0.dp,
        ) {
            DatePicker(state = state, showModeToggle = false)
        }
    }
}
