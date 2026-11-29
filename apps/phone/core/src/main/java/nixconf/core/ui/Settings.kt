package nixconf.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import nixconf.core.R

/** What sits at the end of a [SettingsRow]. */
sealed interface SettingsTrailing {
    data object None : SettingsTrailing

    /** Opens a sub-screen; auto-mirrored. */
    data object Chevron : SettingsTrailing

    /** A current value in `body` fgMuted ("21:00", "3"). */
    data class Value(val text: String) : SettingsTrailing

    /** A [GroveSwitch]. */
    data class Toggle(val checked: Boolean, val onCheckedChange: (Boolean) -> Unit) : SettingsTrailing

    class Custom(val content: @Composable () -> Unit) : SettingsTrailing
}

/**
 * A settings row (§5 `SettingsRow`): leading [icon] (24, fgMuted), [title] in `body`, an
 * optional [supporting] line (`bodySmall`, fgMuted unless [supportingColor] is given:
 * `warning` for "No recovery key"), and [trailing]. The whole row is the target: [onClick]
 * when given; else a [SettingsTrailing.Toggle] row toggles its switch. With both, the row opens
 * [onClick] (a time picker) and the switch toggles on its own.
 */
@Composable
fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: Int? = null,
    supporting: String? = null,
    supportingColor: Color = Color.Unspecified,
    trailing: SettingsTrailing = SettingsTrailing.None,
    onClick: (() -> Unit)? = null,
) {
    val target = when {
        onClick != null -> Modifier.clickable(role = Role.Button, onClick = onClick)
        trailing is SettingsTrailing.Toggle -> Modifier.toggleable(trailing.checked, role = Role.Switch, onValueChange = trailing.onCheckedChange)
        else -> Modifier
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.rowMin)
            .then(target)
            .padding(horizontal = Space.gutter, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = muted, modifier = Modifier.size(Sizes.icon))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (supportingColor == Color.Unspecified) muted else supportingColor,
                )
            }
        }
        when (trailing) {
            SettingsTrailing.None -> Unit
            SettingsTrailing.Chevron -> Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = muted)
            is SettingsTrailing.Value -> Text(trailing.text, style = MaterialTheme.typography.bodyLarge, color = muted)
            // A row that toggles owns the semantics; the switch itself is then just drawn.
            is SettingsTrailing.Toggle -> GroveSwitch(trailing.checked, if (onClick != null) trailing.onCheckedChange else null)
            is SettingsTrailing.Custom -> trailing.content()
        }
    }
}

/**
 * The switch (§5 `Switch`): a 52 × 32 pill; on = ink track with a 24 dp onAccent thumb; off =
 * high track, 2 dp outline ring and a 16 dp outline thumb (M3's geometry, paper colours).
 * [onCheckedChange] null draws it without its own target (inside a toggleable row).
 */
@Composable
fun GroveSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    val g = GroveTheme.colors
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = g.onAccent,
            checkedTrackColor = g.accent,
            checkedBorderColor = Color.Transparent,
            checkedIconColor = g.accent,
            uncheckedThumbColor = c.outline,
            uncheckedTrackColor = c.surfaceContainerHigh,
            uncheckedBorderColor = c.outline,
            uncheckedIconColor = c.surfaceContainerHigh,
            disabledCheckedThumbColor = c.surface,
            disabledCheckedTrackColor = c.surfaceContainer,
            disabledCheckedBorderColor = Color.Transparent,
            disabledUncheckedThumbColor = g.fgFaint,
            disabledUncheckedTrackColor = c.surfaceContainer,
            disabledUncheckedBorderColor = g.fgFaint,
        ),
    )
}
