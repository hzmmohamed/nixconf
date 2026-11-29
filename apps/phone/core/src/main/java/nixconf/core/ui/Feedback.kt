package nixconf.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nixconf.core.R

// Feedback on paper (§1.1, §5): banners and inline confirmations are cards with a 3 dp
// status rule on the start edge, never dimmed dialogs; status blocks fill an empty screen;
// the snackbar is an inversion plate.

/** A [Banner]'s status: the colour of its start rule and icon. */
enum class Tone { Warning, Error, Info }

@Composable
private fun Tone.color(): Color = when (this) {
    Tone.Warning -> GroveTheme.colors.warning
    Tone.Error -> MaterialTheme.colorScheme.error
    Tone.Info -> GroveTheme.colors.info
}

private fun Tone.icon(): Int = when (this) {
    Tone.Warning, Tone.Error -> R.drawable.ic_warning
    Tone.Info -> R.drawable.ic_info
}

/**
 * The card shape shared by [Banner] and [InlineConfirm]: low surface, hairline, radius 12,
 * a 3 dp [tone] rule on the start edge. Announced politely when it appears.
 */
@Composable
private fun RuledCard(tone: Tone, modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(Radius.panel)
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(Border.hairline, GroveTheme.colors.hairline, shape)
            .semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite },
    ) {
        Box(Modifier.width(Border.statusRule).fillMaxHeight().background(tone.color()))
        Row(Modifier.weight(1f).padding(start = 13.dp, top = Space.m, end = Space.m, bottom = Space.m), content = content)
    }
}

/**
 * A one-line status card (§5 `Banner`): [tone] icon and rule, [text] in `bodySmall`, an
 * optional underlined [action] under it ("Add recovery key", "Dismiss").
 */
@Composable
fun Banner(
    text: String,
    tone: Tone,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: () -> Unit = {},
    icon: Int = tone.icon(),
) {
    RuledCard(tone, modifier) {
        Icon(painterResource(icon), contentDescription = null, tint = tone.color(), modifier = Modifier.padding(end = Space.m).size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            if (action != null) UnderlinedAction(action, onAction, MaterialTheme.colorScheme.onSurface)
        }
    }
}

/**
 * An inline confirmation (§5 `InlineConfirm`): the [Banner] shape with a [title], an optional
 * [body] and end-aligned [actions] (Quiet or Paper, then Ink or Danger): "Discard this
 * entry?", "Remove the recovery key?".
 */
@Composable
fun InlineConfirm(
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    tone: Tone = Tone.Warning,
    actions: @Composable RowScope.() -> Unit,
) {
    RuledCard(tone, modifier) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                Modifier.fillMaxWidth().padding(top = Space.m),
                horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

/**
 * A whole-screen state (§5 `StatusBlock`): a centred 48 dp [icon] in fgMuted, [title],
 * [body] and up to two [actions] stacked: empty, locked, needs mic, error.
 */
@Composable
fun StatusBlock(
    icon: Int,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    actions: @Composable ColumnScope.() -> Unit = {},
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Space.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = Space.s).size(Space.xxxl),
        )
        Text(title, style = MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.Center))
        if (body != null) {
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(
            Modifier.padding(top = Space.l),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.s),
            content = actions,
        )
    }
}

/**
 * The paper snackbar (§5 `Snackbar`): the inversion plate, radius 8, 48 high, [message] and
 * at most one underlined [action] ("Undo").
 */
@Composable
fun PaperSnackbar(message: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    val onInverse = MaterialTheme.colorScheme.inverseOnSurface
    Row(
        modifier
            .padding(start = Space.gutter, end = Space.gutter, bottom = Space.m)
            .fillMaxWidth()
            .heightIn(min = Sizes.touch)
            .background(MaterialTheme.colorScheme.inverseSurface, RoundedCornerShape(Radius.control))
            .padding(start = Space.l, end = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, Modifier.weight(1f).padding(vertical = Space.m), style = MaterialTheme.typography.bodyMedium, color = onInverse)
        if (action != null) UnderlinedAction(action, onAction, onInverse, Modifier.padding(horizontal = Space.s))
    }
}

/** A [SnackbarHost] drawing [PaperSnackbar]s; put it in [Screen]'s snackbar slot. */
@Composable
fun PaperSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data: SnackbarData ->
        PaperSnackbar(data.visuals.message, action = data.visuals.actionLabel, onAction = { data.performAction() })
    }
}

/**
 * Shows a paper snackbar for [timeoutMs] (§5: 5 s; M3's own durations are 4 and 10) and
 * returns whether its action was taken.
 */
suspend fun SnackbarHostState.showPaper(message: String, action: String? = null, timeoutMs: Long = 5_000): SnackbarResult =
    coroutineScope {
        val timer = launch {
            delay(timeoutMs)
            currentSnackbarData?.takeIf { it.visuals.message == message }?.dismiss()
        }
        val result = showSnackbar(message, actionLabel = action, duration = SnackbarDuration.Indefinite)
        timer.cancel()
        result
    }

/** An underlined text action with a 48 dp target height ("Undo", "Add recovery key"). */
@Composable
private fun UnderlinedAction(text: String, onClick: () -> Unit, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = Sizes.touch).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge.copy(textDecoration = TextDecoration.Underline),
            color = color,
        )
    }
}
