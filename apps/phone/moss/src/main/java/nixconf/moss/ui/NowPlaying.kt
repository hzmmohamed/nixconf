package nixconf.moss.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.SettingsRow
import nixconf.core.ui.SettingsTrailing
import nixconf.moss.data.MossListener
import nixconf.moss.model.MediaAction
import nixconf.moss.model.Playback
import nixconf.moss.model.Track
import nixconf.moss.model.progress
import nixconf.moss.model.subtitle

// design/moss-media/build.py's glyphs, on a 24 × 24 grid.
private const val PLAY = "M8 5v14l11-7z"
private const val PAUSE = "M7 5h4v14H7zM13 5h4v14h-4z"
private const val NEXT = "M6 6l9 6-9 6zM16 6h2v12h-2z"

/**
 * 15C Strip (design/moss-media, `.np-track` + `.np-row`): a 2 dp ink rule on a hairline track,
 * the title over "artist · app", then pause/play and next. No art (16A). [modifier] carries
 * home's vertical swipes, so swiping up here opens search as on the favourites.
 */
@Composable
fun NowPlayingStrip(t: Track, onAction: (MediaAction) -> Unit, modifier: Modifier = Modifier) {
    val playing = t.playback == Playback.PLAYING
    // The rule moves on once a second while playing; frozen while paused.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(t, playing) {
        now = SystemClock.elapsedRealtime()
        while (playing) {
            delay(1_000)
            now = SystemClock.elapsedRealtime()
        }
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.fillMaxWidth()) {
        val p = progress(t, now)
        // The track hides with the position when the player reports no length.
        Box(
            Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .height(2.dp)
                .background(if (p != null) GroveTheme.colors.hairlineSoft else Color.Transparent),
        ) {
            if (p != null) Box(Modifier.fillMaxHeight().fillMaxWidth(p).background(GroveTheme.colors.accent))
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = nixconf.core.ui.Sizes.touch).padding(start = 24.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val (artist, app) = subtitle(t)
            Column(
                Modifier
                    .weight(1f)
                    .clickable(onClickLabel = "Open $app") { onAction(MediaAction.OPEN) }
                    .padding(vertical = 4.dp),
            ) {
                // Each string sets its own direction (GroveTheme's TextDirection.Content): an
                // Arabic title reads right to left whatever the UI language.
                Text(
                    t.title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = MossType.strong, lineHeight = 22.sp),
                    color = if (playing) MaterialTheme.colorScheme.onSurface else muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    buildAnnotatedString {
                        artist?.let { append(it); append(" ") }
                        withStyle(SpanStyle(color = GroveTheme.colors.fgFaint)) { append(if (artist != null) "· $app" else app) }
                    },
                    style = MossType.hint,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            GlyphButton(if (playing) PAUSE else PLAY, if (playing) "Pause" else "Play") { onAction(MediaAction.PLAY_PAUSE) }
            GlyphButton(NEXT, "Next track") { onAction(MediaAction.NEXT) }
        }
    }
}

@Composable
private fun GlyphButton(path: String, label: String, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurface
    val shape = remember(path) { PathParser().parsePathString(path).toPath() }
    Box(
        Modifier
            .size(nixconf.core.ui.Sizes.touch)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(nixconf.core.ui.Sizes.icon)) {
            scale(size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) { drawPath(shape, color) }
        }
    }
}

/**
 * Settings → Now playing: off until notification access is granted; "access lost" when granted
 * but the system has dropped the listener (HyperOS under battery saver). Opens Android's page.
 */
@Composable
fun NowPlayingRow(onOpen: () -> Unit) {
    val context = LocalContext.current
    val connected by MossListener.connected.collectAsState()
    val granted = remember(connected) { MossListener.granted(context) }
    val lost = granted && !connected
    SettingsRow(
        "Now playing",
        supporting = when {
            lost -> "Access lost: Android dropped Moss's listener. Tap to turn notification access off and on"
            granted -> "On: what plays shows above the type box. Moss ignores notification contents"
            else -> "Off: tap to allow notification access. Moss reads only what plays, never notifications"
        },
        supportingColor = if (lost) GroveTheme.colors.warning else Color.Unspecified,
        trailing = SettingsTrailing.Value(if (granted && !lost) "On" else if (lost) "Lost" else "Off"),
    ) {
        if (lost) MossListener.rebind(context)
        onOpen()
    }
}
