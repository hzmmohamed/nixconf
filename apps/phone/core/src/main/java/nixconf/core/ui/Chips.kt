package nixconf.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import nixconf.core.R

// Chips (§5): 36 high, radius 8, label type. In a FlowRow, give them no vertical spacing:
// each keeps a 48 dp touch target (minimumInteractiveComponentSize), which already leaves
// 12 dp between rows.

private val ChipHeight = 36.dp
private val ChipIcon = 18.dp

/**
 * A choice chip (§5 `ChoiceChip`): hairline when off; on = the inversion plate with a check.
 * [role] is [Role.Checkbox] for a multi-choice set (mood words) or [Role.RadioButton] for a
 * single choice (Today / Yesterday / Pick a date). [leading], if given, replaces the check
 * (and shows when off too): the calendar on "Pick a date", a mood mark on a meta chip.
 */
@Composable
fun ChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    role: Role = Role.Checkbox,
    leading: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(Radius.control)
    val select = if (role == Role.RadioButton) {
        Modifier.selectable(selected = selected, role = role, onClick = onClick)
    } else {
        Modifier.toggleable(value = selected, role = role, onValueChange = { onClick() })
    }
    val plate = if (selected) {
        Modifier.background(MaterialTheme.colorScheme.secondaryContainer, shape)
    } else {
        Modifier.border(Border.hairline, GroveTheme.colors.hairline, shape)
    }
    val content = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
    val icon: (@Composable () -> Unit)? = leading
        ?: if (selected) {
            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(ChipIcon)) }
        } else {
            null
        }
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .height(ChipHeight)
            .clip(shape)
            .then(plate)
            .then(select)
            .padding(start = if (icon != null) 10.dp else 14.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides content) {
            icon?.invoke()
            Text(text, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
        }
    }
}

/** The dashed "+ Add" chip at the end of a chip set (§5 `AddChip`), in fgMuted. */
@Composable
fun AddChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val dash = GroveTheme.colors.hairlineStrong
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .height(ChipHeight)
            .clip(RoundedCornerShape(Radius.control))
            .dashedOutline(dash)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 10.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(painterResource(R.drawable.ic_add), contentDescription = null, tint = muted, modifier = Modifier.size(ChipIcon))
        Text(text, style = MaterialTheme.typography.labelLarge, color = muted, maxLines = 1)
    }
}

/**
 * A model's guess (§5): a dashed `fgFaint` outline round a muted label. [text] says it is a
 * guess ("Guess: 2 · tired"); the dashes only repeat it. [leading] is a dashed mood mark;
 * with [onClick] it is a button.
 */
@Composable
fun GuessChip(
    text: String,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val target = if (onClick != null) Modifier.minimumInteractiveComponentSize() else Modifier
    val click = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
    Row(
        modifier
            .then(target)
            .height(ChipHeight)
            .clip(RoundedCornerShape(Radius.control))
            .dashedOutline(GroveTheme.colors.fgFaint)
            .then(click)
            .padding(start = if (leading != null) 10.dp else 14.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        leading?.invoke()
        Text(text, style = MaterialTheme.typography.labelLarge, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A 1 dp dashed rounded outline (4 on, 3 off): the Add and guess chips. */
internal fun Modifier.dashedOutline(color: Color, radius: Dp = Radius.control) = drawBehind {
    val w = Border.hairline.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(w / 2, w / 2),
        size = Size(size.width - w, size.height - w),
        cornerRadius = CornerRadius(radius.toPx()),
        style = Stroke(width = w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
    )
}
