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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.Radius
import nixconf.moss.model.DayLine

/**
 * The day sheet (idea I1, typed `day` or `w`, a tap on the clock suffix or a weather line): the
 * non-urgent whole, text only, one screen, no scrolling. A paper sheet like the device sheet
 * (`.day-line` in design/_kit/paper.css); [credit] is Open-Meteo's, when weather is on.
 */
@Composable
fun DaySheet(lines: List<DayLine>, credit: String?, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().clickable(onClickLabel = "Close day", onClick = onClose, indication = null, interactionSource = null)) {
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .pointerInput(Unit) { detectTapGestures { } }
                .semantics { paneTitle = "Day" }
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
                "Day",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp),
            )
            lines.forEach { l ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(l.label, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        l.value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f),
                    )
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = GroveTheme.colors.hairlineSoft)
            }
            credit?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 16.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
