package nixconf.moss.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.Radius
import nixconf.moss.model.CommandEntry
import nixconf.moss.model.DeviceRow

/**
 * Every device, fine ones too (3A): a paper sheet from the bottom, no scrim or shadow. Tap a
 * row for its actions; drag down or tap above it to close.
 */
@Composable
fun DeviceSheet(
    rows: List<DeviceRow>,
    checkedAt: String?,
    onRow: (DeviceRow) -> Unit,
    onClose: () -> Unit,
    menuFor: String? = null,
    actions: (String) -> List<CommandEntry> = { emptyList() },
    onAction: (CommandEntry) -> Unit = {},
    onMenuClose: () -> Unit = {},
    checking: Boolean = false,
) {
    Box(Modifier.fillMaxSize().clickable(onClickLabel = "Close devices", onClick = onClose, indication = null, interactionSource = null)) {
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .pointerInput(Unit) { detectTapGestures { } } // taps on the sheet itself don't close it
                .semantics { paneTitle = "Devices" }
                .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(topStart = Radius.panel, topEnd = Radius.panel))
                .pointerInput(Unit) {
                    var pulled = 0f
                    detectVerticalDragGestures(onDragStart = { pulled = 0f }, onVerticalDrag = { _, dy -> pulled += dy }, onDragEnd = { if (pulled > 48 * density) onClose() })
                }
                .windowInsetsPadding(WindowInsets.navigationBars),
        ) {
            HorizontalDivider(color = GroveTheme.colors.hairline)
            Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 32.dp, height = 4.dp).background(GroveTheme.colors.hairlineStrong, RoundedCornerShape(50)))
            }
            Text(
                "Devices",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp),
            )
            rows.forEach { r ->
                Box {
                    Column(
                        Modifier.fillMaxWidth()
                            .then(if (actions(r.name).isNotEmpty()) Modifier.clickable(onClickLabel = "Actions") { onRow(r) } else Modifier)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(r.name, style = MaterialTheme.typography.bodyLarge)
                            Text(" ${r.role}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val faint = GroveTheme.colors.fgFaint
                        val styled = r.states.map { (text, tone) -> text to toneColor(tone) }
                        Text(
                            buildAnnotatedString {
                                styled.forEachIndexed { i, (text, color) ->
                                    if (i > 0) withStyle(SpanStyle(color = faint)) { append(" · ") }
                                    withStyle(SpanStyle(color = color)) { append(text) }
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    PaperMenu(menuFor == r.name, onMenuClose, actions(r.name).map { a -> a.label to { onAction(a) } })
                }
            }
            Text(
                when {
                    checking -> "Checking…"
                    checkedAt != null -> "Checked $checkedAt · tap a device for ssh and its pages"
                    else -> "Not checked yet"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 16.dp),
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}
