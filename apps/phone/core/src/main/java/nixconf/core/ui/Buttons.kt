package nixconf.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import nixconf.core.R

// The four buttons of §5: radius 8, 48 high (56 when large: Record/Write bar, Done), label
// type, no elevation; pressed is the ripple's 10 % tint of the content colour. Disabled is
// the same for all: surfaceContainer fill, fgFaint text.

/** Ink fill: the screen's one primary action (Record, Done, Keep writing). */
@Composable
fun InkButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: Int? = null,
    enabled: Boolean = true,
    large: Boolean = false,
) = PaperSystemButton(text, onClick, modifier, icon, enabled, large, GroveTheme.colors.accent, GroveTheme.colors.onAccent)

/** Low paper with a hairline: secondary actions (Write, Unlock in a status block). */
@Composable
fun PaperButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: Int? = null,
    enabled: Boolean = true,
    large: Boolean = false,
) = PaperSystemButton(
    text, onClick, modifier, icon, enabled, large,
    container = MaterialTheme.colorScheme.surfaceContainerLow,
    content = MaterialTheme.colorScheme.onSurface,
    border = BorderStroke(Border.hairline, GroveTheme.colors.hairline),
)

/**
 * Text only (Cancel, Skip, Dismiss); [destructive] draws it in `error` (Discard), [ink] in the
 * ink (Write's Save in the top bar: where input goes). A quiet button keeps the 48 dp target
 * but only 12 dp side padding.
 */
@Composable
fun QuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: Int? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    large: Boolean = false,
    ink: Boolean = false,
) = PaperSystemButton(
    text, onClick, modifier, icon, enabled, large,
    container = Color.Transparent,
    content = when {
        destructive -> MaterialTheme.colorScheme.error
        ink -> GroveTheme.colors.accent
        else -> MaterialTheme.colorScheme.onSurface
    },
    horizontalPadding = Space.m,
    disabledContainer = Color.Transparent,
)

/** `error` fill: only inside a confirmation (Remove the recovery key). */
@Composable
fun DangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: Int? = null,
    enabled: Boolean = true,
    large: Boolean = false,
) = PaperSystemButton(text, onClick, modifier, icon, enabled, large, MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)

@Composable
private fun PaperSystemButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
    icon: Int?,
    enabled: Boolean,
    large: Boolean,
    container: Color,
    content: Color,
    border: BorderStroke? = null,
    horizontalPadding: Dp = 20.dp,
    disabledContainer: Color = MaterialTheme.colorScheme.surfaceContainer,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = if (large) Sizes.primary else Sizes.touch),
        enabled = enabled,
        shape = RoundedCornerShape(Radius.control),
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = disabledContainer,
            disabledContentColor = GroveTheme.colors.fgFaint,
        ),
        elevation = null,
        border = if (enabled) border else null,
        contentPadding = PaddingValues(horizontal = horizontalPadding),
    ) {
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(if (large) 22.dp else 20.dp))
            Spacer(Modifier.width(Space.s))
        }
        Text(text, style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** The three states of [RecordButton]. */
enum class RecordState { Idle, Starting, Recording }

/**
 * The record circle (§5 `RecordButton`), [size] 56 (Home, widget-like spots) or 96
 * ([Sizes.stop], the record screen): idle = ink with a mic, starting = surfaceContainer with
 * a spinner (disabled), recording = `error` with a stop square. [label] is the action it
 * performs ("Record", "Stop"); [stateLabel], if given, is announced as its state
 * ("Starting…", "Recording").
 */
@Composable
fun RecordButton(
    state: RecordState,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = Sizes.primary,
    stateLabel: String? = null,
) {
    val (fill, ink) = when (state) {
        RecordState.Idle -> GroveTheme.colors.accent to GroveTheme.colors.onAccent
        RecordState.Starting -> MaterialTheme.colorScheme.surfaceContainer to GroveTheme.colors.fgFaint
        RecordState.Recording -> MaterialTheme.colorScheme.error to MaterialTheme.colorScheme.onError
    }
    Surface(
        onClick = onClick,
        enabled = state != RecordState.Starting,
        shape = CircleShape,
        color = fill,
        contentColor = ink,
        modifier = modifier.size(size).semantics {
            contentDescription = label
            if (stateLabel != null) stateDescription = stateLabel
        },
    ) {
        Box(contentAlignment = Alignment.Center) {
            when (state) {
                RecordState.Idle -> Icon(painterResource(R.drawable.ic_mic), contentDescription = null, modifier = Modifier.size(size * 0.4f))
                RecordState.Starting -> CircularProgressIndicator(
                    modifier = Modifier.size(size * 0.4f),
                    color = ink,
                    strokeWidth = size * 0.04f,
                )
                RecordState.Recording -> Icon(painterResource(R.drawable.ic_stop), contentDescription = null, modifier = Modifier.size(size * 0.42f))
            }
        }
    }
}

/** A round icon button on the ink (play/pause in the player): [size] 56, ink fill. */
@Composable
fun InkCircleButton(icon: Int, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = Sizes.primary) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = GroveTheme.colors.accent,
        contentColor = GroveTheme.colors.onAccent,
        modifier = modifier.size(size).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(size * 0.46f))
        }
    }
}

/** A paper circle (Mark next to Stop): low surface, hairline, fg icon. */
@Composable
fun PaperCircleButton(icon: Int, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = Sizes.primary) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(Border.hairline, GroveTheme.colors.hairline),
        modifier = modifier.size(size).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(size * 0.42f))
        }
    }
}
