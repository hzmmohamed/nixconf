package nixconf.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// Mood is ink height, never red→green (§1.5): five steps, bar height only.

/** The step heights of [MoodScale] and [MoodMark], pure so they can be tested on the JVM. */
object MoodSteps {
    const val MIN = 1
    const val MAX = 5
    val range = MIN..MAX

    /** A [MoodScale] cell's bar: 4 + (n − 1) · 4.5 dp, so 4, 8.5, 13, 17.5, 22. */
    fun scaleBarDp(n: Int): Float {
        require(n in range) { "mood $n outside $range" }
        return 4f + (n - 1) * 4.5f
    }

    /**
     * A [MoodMark]'s bar in a mark [maxDp] tall: 4 dp for 1 up to [maxDp] for 5, in even
     * steps rounded to whole dp (20 tall: 4, 8, 12, 16, 20; 24 tall: 4, 9, 14, 19, 24).
     */
    fun markBarDp(n: Int, maxDp: Int): Int {
        require(n in range) { "mood $n outside $range" }
        require(maxDp >= 4) { "mark $maxDp dp is shorter than the 4 dp bar" }
        return (4 + (n - 1) * (maxDp - 4) / 4f).roundToInt()
    }
}

/**
 * The 1–5 mood scale (§5 `MoodScale`): five cells in a `selectableGroup`, each an ink bar of
 * [MoodSteps.scaleBarDp]; the [selected] cell is the inversion plate with an onInverse bar.
 * [lowLabel]/[highLabel] caption the ends ("low", "good"); [describe] gives each cell's
 * announcement ("Mood 4 of 5"). [onSelect] gets the tapped step; tapping the selected one
 * again is the caller's to treat as a clear.
 */
@Composable
fun MoodScale(
    selected: Int?,
    onSelect: (Int) -> Unit,
    lowLabel: String,
    highLabel: String,
    describe: (Int) -> String,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            for (n in MoodSteps.range) MoodCell(n, n == selected, { onSelect(n) }, describe(n), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            val caption = MaterialTheme.typography.labelMedium
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            Text(lowLabel, style = caption, color = muted)
            Text(highLabel, style = caption, color = muted)
        }
    }
}

@Composable
private fun MoodCell(n: Int, selected: Boolean, onClick: () -> Unit, description: String, modifier: Modifier) {
    val shape = RoundedCornerShape(Radius.control)
    val plate = if (selected) {
        Modifier.background(MaterialTheme.colorScheme.secondaryContainer, shape)
    } else {
        Modifier.border(Border.hairline, GroveTheme.colors.hairline, shape)
    }
    val bar = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else GroveTheme.colors.accent
    Box(
        modifier
            .height(52.dp)
            .clip(shape)
            .then(plate)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(width = 10.dp, height = 22.dp)) {
            val h = MoodSteps.scaleBarDp(n).dp.toPx()
            val w = 6.dp.toPx()
            drawRoundRect(bar, Offset((size.width - w) / 2, size.height - h), Size(w, h), CornerRadius(w / 2))
        }
    }
}

/**
 * The inline mood mark (§5 `MoodMark`): an ink bar [width] wide, [MoodSteps.markBarDp] of
 * [height] tall, bottom-aligned; a `fgFaint` dot for an entry without a mood ([mood] null);
 * a dashed ink outline for a model's [guess] (later). Decorative: the row or day that holds
 * it describes the mood.
 */
@Composable
fun MoodMark(
    mood: Int?,
    modifier: Modifier = Modifier,
    guess: Boolean = false,
    height: Dp = 20.dp,
    width: Dp = 4.dp,
    color: Color = GroveTheme.colors.accent,
) {
    val faint = GroveTheme.colors.fgFaint
    Canvas(modifier.size(width = width + 4.dp, height = height).clearAndSetSemantics { }) {
        val w = width.toPx()
        val x = (size.width - w) / 2
        if (mood == null) {
            val r = 2.dp.toPx() + (w - 4.dp.toPx()) / 4
            drawCircle(faint, radius = r, center = Offset(size.width / 2, size.height - r - 1.dp.toPx()))
            return@Canvas
        }
        val h = MoodSteps.markBarDp(mood, height.value.roundToInt()).dp.toPx()
        if (guess) {
            val s = 1.4.dp.toPx()
            drawRoundRect(
                color,
                Offset(x + s / 2, size.height - h + s / 2),
                Size(w - s, h - s),
                CornerRadius(w / 2),
                style = Stroke(width = s, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx()))),
            )
        } else {
            drawRoundRect(color, Offset(x, size.height - h), Size(w, h), CornerRadius(w / 2))
        }
    }
}
