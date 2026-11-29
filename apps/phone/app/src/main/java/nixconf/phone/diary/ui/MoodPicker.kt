package nixconf.phone.diary.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import nixconf.phone.R
import nixconf.phone.diary.Mood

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

    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(stringResource(R.string.diary_mood_title), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (i in 1..5) {
                FilterChip(
                    selected = scale == i,
                    onClick = { scale = if (scale == i) null else i },
                    label = { Text(i.toString()) },
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (word in DEFAULT_MOOD_WORDS) {
                FilterChip(
                    selected = word in words,
                    onClick = { words = if (word in words) words - word else words + word },
                    label = { Text(word) },
                )
            }
        }
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onSkip) { Text(stringResource(R.string.diary_mood_skip)) }
            Button(onClick = { onSave(MoodChoice(scale, words)) }) { Text(stringResource(R.string.diary_mood_save)) }
        }
    }
}
