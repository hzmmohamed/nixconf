package nixconf.core.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.sin
import nixconf.core.R

// Previews of the component kit (Android Studio): every component light, dark and at 200 %
// font size, each both left-to-right and right-to-left (LocalLayoutDirection, so the sample
// text keeps its own direction as it would in either UI locale). Sample text is invented:
// English, Egyptian Arabic and mixed lines. Nothing here ships in a screen.

@Preview(name = "light", widthDp = 360, showBackground = true)
@Preview(name = "dark", widthDp = 360, showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "200 %", widthDp = 360, showBackground = true, fontScale = 2f)
private annotation class KitPreviews

private class Directions : PreviewParameterProvider<LayoutDirection> {
    override val values = sequenceOf(LayoutDirection.Ltr, LayoutDirection.Rtl)
}

@Composable
private fun Kit(direction: LayoutDirection, content: @Composable ColumnScope.() -> Unit) {
    GroveTheme {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            Surface {
                Column(Modifier.padding(vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.m), content = content)
            }
        }
    }
}

@KitPreviews
@Composable
private fun TopBarPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = Kit(dir) {
    TopBar("Grove", large = true, actions = listOf(
        TopBarAction(R.drawable.ic_cloud, "Sync: 2 entries waiting", dot = true) {},
        TopBarAction(R.drawable.ic_search, "Search") {},
    ))
    TopBar(
        "Sunday 29 Nov",
        nav = NavIcon.Back,
        navLabel = "Back",
        subtitle = "21:12 · 3:24",
        overflow = listOf(MenuItem("Change day") {}, MenuItem("Hide", destructive = true) {}),
        overflowLabel = "More",
    )
    TopBar("New entry", nav = NavIcon.Close, navLabel = "Close")
}

@KitPreviews
@Composable
private fun ButtonsPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = Kit(dir) {
    FlowRow(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        InkButton("Record", {}, icon = R.drawable.ic_mic, large = true)
        PaperButton("Write", {}, icon = R.drawable.ic_edit, large = true)
        QuietButton("Cancel", {})
        QuietButton("Discard", {}, icon = R.drawable.ic_delete, destructive = true)
        DangerButton("Remove", {})
        InkButton("Done", {}, enabled = false)
    }
    Row(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        RecordButton(RecordState.Idle, {}, "Record")
        RecordButton(RecordState.Starting, {}, "Record", stateLabel = "Starting")
        RecordButton(RecordState.Recording, {}, "Stop", stateLabel = "Recording")
        PaperCircleButton(R.drawable.ic_add, "Mark", {})
    }
    Row(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        RecordButton(RecordState.Recording, {}, "Stop", size = Sizes.stop)
    }
}

@KitPreviews
@Composable
private fun ChipsPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = Kit(dir) {
    FlowRow(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        ChoiceChip("calm", selected = false, onClick = {})
        ChoiceChip("heavy", selected = true, onClick = {})
        ChoiceChip("مبسوط", selected = true, onClick = {})
        ChoiceChip("قلقان", selected = false, onClick = {})
        AddChip("Add", {})
    }
    FlowRow(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        GuessChip("Guess: 2 · tired", leading = { MoodMark(2, guess = true, height = 16.dp) })
        GuessChip("Guess: \u2068قلقان\u2069", onClick = {})
    }
    FlowRow(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        ChoiceChip("Today", selected = true, onClick = {}, role = Role.RadioButton)
        ChoiceChip("Yesterday", selected = false, onClick = {}, role = Role.RadioButton)
        ChoiceChip(
            "Pick a date",
            selected = false,
            onClick = {},
            role = Role.RadioButton,
            leading = { Icon(painterResource(R.drawable.ic_calendar_today), null, Modifier.size(18.dp)) },
        )
    }
}

@KitPreviews
@Composable
private fun NameChipsPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = Kit(dir) {
    FlowRow(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        NameChip("خطوبة كريم", R.drawable.ic_event, suggested = false, onClick = {}, onKeep = null, onDrop = null)
        NameChip("وادي دجلة", R.drawable.ic_place, suggested = true, onClick = {}, onKeep = {}, onDrop = {},
            keepLabel = "Keep \u2068وادي دجلة\u2069", dropLabel = "Drop \u2068وادي دجلة\u2069")
        NameChip("the Corniche", R.drawable.ic_place, suggested = true, onClick = {}, onKeep = {}, onDrop = {},
            keepLabel = "Keep \u2068the Corniche\u2069", dropLabel = "Drop \u2068the Corniche\u2069")
        NameChip("الكوربة", R.drawable.ic_place, suggested = false, onClick = {}, onKeep = null, onDrop = null)
    }
    FlowRow(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        NameChip("تيتا", null, suggested = false, onClick = {}, onKeep = null, onDrop = null)
        NameChip("Omar", null, suggested = true, onClick = {}, onKeep = {}, onDrop = {}, keepLabel = "Keep Omar", dropLabel = "Drop Omar")
        // Read-only (the book wouldn't open): a suggestion without its ✓ ✕.
        NameChip("نور", null, suggested = true, onClick = {}, onKeep = null, onDrop = null)
        NameChip("Christmas market in Zamalek with everyone", R.drawable.ic_event, suggested = true, onClick = {}, onKeep = null, onDrop = null)
    }
}

@KitPreviews
@Composable
private fun MoodPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = Kit(dir) {
    MoodScale(3, {}, "low", "good", { "Mood $it of 5" }, Modifier.padding(horizontal = Space.gutter))
    Row(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        for (n in MoodSteps.range) MoodMark(n)
        MoodMark(null)
        MoodMark(2, guess = true)
    }
    WeekStrip(sampleWeek)
}

private val sampleWeek = listOf(
    WeekDay("M", 3, true, false, "Monday, 1 entry, mood 3 of 5"),
    WeekDay("T", null, false, false, "Tuesday, no entries"),
    WeekDay("W", 2, true, false, "Wednesday, mood guessed 2 of 5", guess = true),
    WeekDay("T", 4, true, false, "Thursday, 2 entries, mood 4 of 5"),
    WeekDay("F", null, true, false, "Friday, 1 entry, no mood"),
    WeekDay("S", 2, true, false, "Saturday, 1 entry, mood 2 of 5"),
    WeekDay("S", 5, true, true, "Today, Sunday, 1 entry, mood 5 of 5"),
)

@KitPreviews
@Composable
private fun JournalPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = Kit(dir) {
    Column {
        DayHeader("Today")
        EntryRow(R.drawable.ic_mic, "21:12", listOf(MetaSegment("3:24"), MetaSegment("calm, grateful")), null, 4, {})
        EntryRow(
            R.drawable.ic_edit,
            "09:48",
            listOf(MetaSegment("38 words")),
            "الـ meeting اتأجل لبكرة، so I went for a long walk instead.",
            null,
            {},
        )
        DayHeader("Thu 26 Nov")
        EntryRow(R.drawable.ic_mic, "23:05", listOf(MetaSegment("0:41"), MetaSegment("Interrupted", warning = true)), null, 2, {})
        EntryRow(R.drawable.ic_edit, "08:30", listOf(MetaSegment("about Tue")), "حاسس إني محتاج أنام بدري الأسبوع ده.", 3, {})
        DayHeader("12 Mar 2025")
        EntryRow(R.drawable.ic_mic, "18:02", listOf(MetaSegment("1:10"), MetaSegment("Imported")), null, null, {}, showMood = false)
    }
}

private val sampleLevels = List(48) { i -> 0.2f + 0.8f * (((i * 37) % 11) / 10f) * (0.6f + 0.4f * sin(i / 3.1f)) }

@KitPreviews
@Composable
private fun AudioPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = Kit(dir) {
    Waveform(sampleLevels, Modifier.padding(horizontal = Space.gutter).fillMaxWidth().height(64.dp), inkLast = 14)
    Waveform(sampleLevels, Modifier.padding(horizontal = Space.gutter).fillMaxWidth().height(64.dp), played = 0.4f)
    Column {
        TranscriptLine("0:00", "Walked home the long way, past the bakery.", playing = false, onClick = {})
        TranscriptLine("0:12", "النهارده الصبح نزلت بدري، والشارع كان فاضي.", playing = true, onClick = {})
        TranscriptLine("0:31", "I finally finished the bookshelf, الحمد لله.", playing = false, onClick = {})
    }
    PlayerBar(
        positionMs = 81_000,
        durationMs = 204_000,
        playing = false,
        onPlayPause = {},
        onSeek = {},
        onBack10 = {},
        onForward10 = {},
        speedLabel = "1×",
        onSpeed = {},
        format = { ms -> "%d:%02d".format(Locale.ROOT, ms / 60_000, ms / 1000 % 60) },
        labels = PlayerLabels("Play", "Pause", "Back 10 seconds", "Forward 10 seconds", "Speed", "Position", "More"),
        marks = listOf(40_000, 150_000),
        onMore = {},
    )
}

@KitPreviews
@Composable
private fun FeedbackPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = Kit(dir) {
    Column(Modifier.padding(horizontal = Space.gutter), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Banner("New entries open only on this phone.", Tone.Warning, action = "Add recovery key")
        Banner("Couldn't save the mood; the recording is kept.", Tone.Error)
        Banner("Your weekly review is ready.", Tone.Info, action = "Start")
        InlineConfirm("Discard this entry?", body = "What you wrote hasn't been saved.") {
            QuietButton("Discard", {}, destructive = true)
            InkButton("Keep writing", {})
        }
    }
    StatusBlock(R.drawable.ic_lock, "Unlock to see your entries", body = "Recording still works while locked.") {
        PaperButton("Unlock", {})
    }
    PaperSnackbar("Entry hidden", action = "Undo")
}

@KitPreviews
@Composable
private fun SettingsPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) = Kit(dir) {
    Column {
        Text(
            "Reminders",
            Modifier.padding(start = Space.gutter, top = Space.sectionAbove, bottom = Space.sectionBelow),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SettingsRow("Daily reminder", icon = R.drawable.ic_notifications, supporting = "21:00",
            trailing = SettingsTrailing.Toggle(true) {}, onClick = {})
        SettingsRow("Weekly review", icon = R.drawable.ic_calendar_view_week, supporting = "Off",
            trailing = SettingsTrailing.Toggle(false) {})
        SettingsRow("Recovery key", icon = R.drawable.ic_key, supporting = "Not set: entries open only on this phone",
            supportingColor = GroveTheme.colors.warning, trailing = SettingsTrailing.Chevron, onClick = {})
        SettingsRow("Hidden entries", icon = R.drawable.ic_visibility_off, trailing = SettingsTrailing.Value("3"), onClick = {})
        Row(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            GroveSwitch(true, {})
            GroveSwitch(false, {})
            GroveSwitch(true, {}, enabled = false)
        }
    }
}

@KitPreviews
@Composable
private fun ScreenPreview(@PreviewParameter(Directions::class) dir: LayoutDirection) {
    GroveTheme {
        CompositionLocalProvider(LocalLayoutDirection provides dir) {
            Screen(
                Modifier.height(480.dp),
                topBar = { TopBar("Settings", nav = NavIcon.Back, navLabel = "Back") },
                bottomBar = {
                    Row(Modifier.padding(Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        InkButton("Record", {}, Modifier.weight(1f), icon = R.drawable.ic_mic, large = true)
                        PaperButton("Write", {}, icon = R.drawable.ic_edit, large = true)
                    }
                },
                snackbarHost = { PaperSnackbar("Entry hidden", action = "Undo") },
            ) {
                for (i in 1..8) SettingsRow("Row $i", supporting = "Supporting text", trailing = SettingsTrailing.Chevron, onClick = {})
            }
        }
    }
}
