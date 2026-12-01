package nixconf.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import nixconf.core.R

// Audio pieces (§5): the waveform, the docked player and a transcript line. Playback runs
// left to right in every locale (Material's bidirectionality rule for media: the controls and
// the progress show the direction of the tape, not of reading), so these force LTR inside.

/**
 * Bars of a recording (§5 `Waveform`): [levels] are 0–1, one bar each, 2 dp apart, radius
 * ≤ 2, at least 3 dp tall, centred. Colouring: with [played] (0–1 of the whole) the played
 * part is ink and the rest `hairlineStrong` (Entry); else with [inkLast] the newest
 * [inkLast] bars are ink and older ones `hairlineStrong` (the live record screen); else all
 * `fgFaint`. [pauses] (0–1 of the whole) open a gap there with a dashed line (where the
 * recording was paused). Decorative: nothing is announced.
 */
@Composable
fun Waveform(levels: List<Float>, modifier: Modifier = Modifier, played: Float? = null, inkLast: Int = 0, pauses: List<Float> = emptyList()) {
    val ink = GroveTheme.colors.accent
    val strong = GroveTheme.colors.hairlineStrong
    val faint = GroveTheme.colors.fgFaint
    val dash = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier.clearAndSetSemantics { }) {
        val n = levels.size
        if (n == 0) return@Canvas
        val gap = 2.dp.toPx()
        // Each pause takes a gap's width out of the bars: before bar [at], a dashed line in it.
        val gapAt = pauses.map { (it.coerceIn(0f, 1f) * n).roundToInt().coerceIn(1, n - 1) }.distinct().sorted().takeIf { n > 1 }.orEmpty()
        val pauseW = 10.dp.toPx()
        val bw = ((size.width - (n - 1) * gap - gapAt.size * pauseW) / n).coerceAtLeast(1f)
        val radius = minOf(bw / 2, 2.dp.toPx())
        val minH = 3.dp.toPx()
        val playedBars = played?.let { (it.coerceIn(0f, 1f) * n) }
        var x = 0f
        levels.forEachIndexed { i, level ->
            if (i in gapAt) {
                val mx = x + pauseW / 2 - gap / 2
                drawLine(
                    dash,
                    Offset(mx, 4.dp.toPx()),
                    Offset(mx, size.height - 4.dp.toPx()),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())),
                )
                x += pauseW
            }
            val h = maxOf(minH, level.coerceIn(0f, 1f) * size.height)
            val color = when {
                playedBars != null -> if (i < playedBars) ink else strong
                inkLast > 0 -> if (i >= n - inkLast) ink else strong
                else -> faint
            }
            drawRoundRect(color, Offset(x, (size.height - h) / 2), Size(bw, h), CornerRadius(radius))
            x += bw + gap
        }
    }
}

/** What [PlayerBar]'s controls announce; the app passes its own strings. */
@Immutable
data class PlayerLabels(
    val play: String,
    val pause: String,
    val back10: String,
    val forward10: String,
    val speed: String,
    val position: String,
    val more: String = "",
)

/**
 * The docked player (§5 `PlayerBar`): a hairline on top, the scrubber (4 dp
 * `surfaceContainerHigh` track, ink played part and 16 dp ink thumb; tap or drag to seek, the
 * thumb follows the finger and [onSeek] fires on release), [marks] as ticks on the track,
 * elapsed / total in caption digits ([format] turns ms into "1:04"), then speed · −10 s ·
 * play/pause 56 ink · +10 s · overflow ([onMore], hidden when null). [docked] false drops the
 * hairline and background, for a player inside a card.
 */
@Composable
fun PlayerBar(
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    onPlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onBack10: () -> Unit,
    onForward10: () -> Unit,
    speedLabel: String,
    onSpeed: () -> Unit,
    format: (Long) -> String,
    labels: PlayerLabels,
    modifier: Modifier = Modifier,
    marks: List<Long> = emptyList(),
    onMore: (() -> Unit)? = null,
    docked: Boolean = true,
    /** Where the recording was paused (ms): a dashed line across the track. */
    pauses: List<Long> = emptyList(),
) {
    val hairline = GroveTheme.colors.hairline
    val frame = if (docked) {
        Modifier
            .background(MaterialTheme.colorScheme.surface)
            .drawBehind { drawRect(hairline, size = Size(size.width, Border.hairline.toPx())) }
            .padding(start = Space.gutter, end = Space.gutter, bottom = Space.s)
    } else {
        Modifier
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(modifier.fillMaxWidth().then(frame)) {
            var dragMs by remember { mutableStateOf<Long?>(null) }
            val shownMs = dragMs ?: positionMs
            Scrubber(
                positionMs = shownMs,
                durationMs = durationMs,
                marks = marks,
                pauses = pauses,
                label = labels.position,
                valueLabel = "${format(shownMs)} / ${format(durationMs)}",
                onDrag = { dragMs = it },
                onSeek = {
                    dragMs = null
                    onSeek(it)
                },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val caption = MaterialTheme.typography.labelMedium
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                Text(format(shownMs), style = caption, color = muted, modifier = Modifier.clearAndSetSemantics { })
                Text(format(durationMs), style = caption, color = muted, modifier = Modifier.clearAndSetSemantics { })
            }
            Row(
                Modifier.fillMaxWidth().padding(top = Space.xs),
                horizontalArrangement = Arrangement.spacedBy(Space.xl, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(Sizes.touch)
                        .clickable(role = Role.Button, onClick = onSpeed)
                        .semantics { contentDescription = labels.speed; stateDescription = speedLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        speedLabel,
                        style = MaterialTheme.typography.labelLarge.copy(textAlign = TextAlign.Center),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                IconButton(onClick = onBack10) {
                    Icon(painterResource(R.drawable.ic_replay_10), contentDescription = labels.back10, modifier = Modifier.size(28.dp))
                }
                InkCircleButton(
                    icon = if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow,
                    label = if (playing) labels.pause else labels.play,
                    onClick = onPlayPause,
                )
                IconButton(onClick = onForward10) {
                    Icon(painterResource(R.drawable.ic_forward_10), contentDescription = labels.forward10, modifier = Modifier.size(28.dp))
                }
                if (onMore != null) {
                    IconButton(onClick = onMore) { Icon(painterResource(R.drawable.ic_more_vert), contentDescription = labels.more) }
                } else {
                    Box(Modifier.size(Sizes.touch))
                }
            }
        }
    }
}

/**
 * The scrubber: 48 dp tall for the touch target, the 4 dp track centred in it. [onDrag] gets
 * the position under the finger while it moves, [onSeek] the final one (and a tap's). Exposed
 * to accessibility as an adjustable progress ([setProgress] seeks).
 */
@Composable
private fun Scrubber(
    positionMs: Long,
    durationMs: Long,
    marks: List<Long>,
    pauses: List<Long>,
    label: String,
    valueLabel: String,
    onDrag: (Long) -> Unit,
    onSeek: (Long) -> Unit,
) {
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    val ink = GroveTheme.colors.accent
    val tick = MaterialTheme.colorScheme.onSurfaceVariant
    val duration = durationMs.coerceAtLeast(1L)
    val drag by rememberUpdatedState(onDrag)
    val seek by rememberUpdatedState(onSeek)
    val thumb = 8.dp
    fun msAt(x: Float, width: Int, thumbPx: Float): Long {
        val usable = (width - 2 * thumbPx).coerceAtLeast(1f)
        return (((x - thumbPx) / usable).coerceIn(0f, 1f) * duration).toLong()
    }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(Sizes.touch)
            .semantics {
                contentDescription = label
                stateDescription = valueLabel
                progressBarRangeInfo = ProgressBarRangeInfo(positionMs.toFloat(), 0f..duration.toFloat())
                setProgress { target ->
                    seek(target.toLong().coerceIn(0L, duration))
                    true
                }
            }
            .pointerInput(duration) {
                val t = thumb.toPx()
                detectTapGestures { seek(msAt(it.x, size.width, t)) }
            }
            .pointerInput(duration) {
                val t = thumb.toPx()
                var last = 0L
                detectHorizontalDragGestures(
                    onDragStart = { last = msAt(it.x, size.width, t); drag(last) },
                    onDragEnd = { seek(last) },
                    onDragCancel = { seek(last) },
                ) { change, _ ->
                    last = msAt(change.position.x, size.width, t)
                    drag(last)
                }
            },
    ) {
        val t = thumb.toPx()
        val h = 4.dp.toPx()
        val y = size.height / 2
        val start = t
        val width = size.width - 2 * t
        val x = start + width * (positionMs.coerceIn(0L, duration).toFloat() / duration)
        drawRoundRect(track, Offset(start, y - h / 2), Size(width, h), CornerRadius(h / 2))
        drawRoundRect(ink, Offset(start, y - h / 2), Size(x - start, h), CornerRadius(h / 2))
        val tickW = 2.dp.toPx()
        val tickH = 10.dp.toPx()
        for (mark in marks) {
            val mx = start + width * (mark.coerceIn(0L, duration).toFloat() / duration)
            drawRect(tick, Offset(mx - tickW / 2, y - tickH / 2), Size(tickW, tickH))
        }
        val dashOn = 2.dp.toPx()
        for (p in pauses) {
            val px = start + width * (p.coerceIn(0L, duration).toFloat() / duration)
            drawLine(
                tick,
                Offset(px, y - 9.dp.toPx()),
                Offset(px, y + 9.dp.toPx()),
                strokeWidth = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashOn, dashOn)),
            )
        }
        drawCircle(ink, radius = t, center = Offset(x, y))
    }
}

/**
 * One transcript sentence (§5 `TranscriptLine`): the [time] in a 30 dp caption column
 * (`fgFaint`; ink and medium when [playing]) and the sentence in `body`, its direction its
 * own; the playing one sits on a `tint10` plate. Tap = play from there.
 */
@Composable
fun TranscriptLine(time: String, text: String, playing: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(Radius.control)
    Row(
        modifier
            .fillMaxWidth()
            .background(if (playing) GroveTheme.colors.tint10 else MaterialTheme.colorScheme.surface, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.s, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            time,
            modifier = Modifier.widthIn(min = 30.dp).padding(top = Space.xs),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (playing) FontWeight.Medium else null),
            color = if (playing) GroveTheme.colors.accent else GroveTheme.colors.fgFaint,
            maxLines = 1,
        )
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
}

