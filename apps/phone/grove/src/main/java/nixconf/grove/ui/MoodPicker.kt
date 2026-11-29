package nixconf.grove.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import nixconf.core.ui.ChoiceChip
import nixconf.core.ui.InkButton
import nixconf.core.ui.MoodScale
import nixconf.core.ui.MoodSteps
import nixconf.core.ui.QuietButton
import nixconf.grove.R
import nixconf.grove.Mood

// The mood tap, after Stop: a 1-5 scale and a handful of words, both
// skippable. Kept separate from the Entry/Mood model (Task 1) so the UI
// can hold an in-progress, possibly-empty choice before it ever becomes
// one - [toMood] is the only place that decides whether there is a mood
// to save at all.

/** Mood words offered by the tap, fixed order - also the order [toMood] round-trips them in. */
val DEFAULT_MOOD_WORDS = listOf("calm", "light", "heavy", "restless", "tired", "grateful")

/** What the mood tap screen has gathered so far; either half may be empty. */
data class MoodChoice(val scale: Int? = null, val words: Set<String> = emptySet())

/** Null when neither half was picked (a Skip, or a Save with nothing chosen) - nothing worth storing. */
fun MoodChoice.toMood(): Mood? {
    if (scale == null && words.isEmpty()) return null
    return Mood(scale = scale, words = DEFAULT_MOOD_WORDS.filter { it in words })
}

/**
 * The mood tap itself: [onSkip] saves no mood at all; [onSave] always fires with whatever was
 * picked, even if that's nothing (the caller runs it through [toMood]).
 */
@Composable
fun MoodPicker(onSkip: () -> Unit, onSave: (MoodChoice) -> Unit) {
    var scale by remember { mutableStateOf<Int?>(null) }
    var words by remember { mutableStateOf<Set<String>>(emptySet()) }
    val context = LocalContext.current

    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(stringResource(R.string.diary_mood_title), style = MaterialTheme.typography.titleMedium)
        MoodScale(
            selected = scale,
            onSelect = { i -> scale = if (scale == i) null else i },
            lowLabel = stringResource(R.string.diary_mood_low),
            highLabel = stringResource(R.string.diary_mood_high),
            describe = { i -> context.getString(R.string.diary_mood_of, i, MoodSteps.MAX) },
            modifier = Modifier.padding(vertical = 12.dp),
        )
        // No vertical spacing: each chip's 48 dp target already leaves 12 dp between rows.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (word in DEFAULT_MOOD_WORDS) {
                ChoiceChip(
                    text = word,
                    selected = word in words,
                    onClick = { words = if (word in words) words - word else words + word },
                )
            }
        }
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietButton(stringResource(R.string.diary_mood_skip), onClick = onSkip)
            InkButton(stringResource(R.string.diary_mood_save), onClick = { onSave(MoodChoice(scale, words)) })
        }
    }
}
