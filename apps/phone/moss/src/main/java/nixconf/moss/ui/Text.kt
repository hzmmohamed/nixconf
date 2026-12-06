package nixconf.moss.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import nixconf.core.ui.GroveTheme
import nixconf.moss.model.Tone

/** Moss's own type (design/_kit/paper.css: .hint 13/18, .fav 24/28, prompt 16/24). */
object MossType {
    val hint: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp)
    val favourite: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.bodyLarge.copy(fontSize = 24.sp, lineHeight = 28.sp)
    val prompt: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.bodyLarge
    val clock: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.headlineLarge
    val strong = FontWeight.Medium
}

/** Hue-fixed status text: muted, warning, error; null = off or unknown (still a fact: muted, not faint, audit F31). */
@Composable
@ReadOnlyComposable
fun toneColor(t: Tone?): Color = when (t) {
    Tone.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant
    Tone.WARNING -> GroveTheme.colors.warning
    Tone.ERROR -> MaterialTheme.colorScheme.error
    null -> MaterialTheme.colorScheme.onSurfaceVariant
}
