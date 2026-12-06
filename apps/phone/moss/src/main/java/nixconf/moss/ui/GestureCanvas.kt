package nixconf.moss.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.Radius
import nixconf.moss.model.MIN_STROKE_DP
import nixconf.moss.model.GestureFeedback
import nixconf.moss.model.Pt
import nixconf.moss.model.longPressLeft

/**
 * The empty middle of home (4A): one stroke draws an ink trail (6 dp, round) that fades in
 * 210 ms; release hands it to [onStroke]. A stroke under 48 dp is a tap: two taps call
 * [onDoubleTap] (unused on home: locking needed an accessibility service, which Play Protect
 * blocks in sideloaded apps), a still long press opens settings. The matched name shows as a plate.
 */
@Composable
fun GestureCanvas(
    onStroke: (List<Pt>) -> Boolean,
    onDoubleTap: () -> Unit,
    onLongPress: () -> Unit,
    plate: String?,
    onPlateShown: () -> Unit,
    modifier: Modifier = Modifier,
    feedback: GestureFeedback = GestureFeedback.INK,
) {
    val haptics = LocalHapticFeedback.current
    val points = remember { mutableStateListOf<Offset>() }
    val alpha = remember { Animatable(1f) }
    val ink = GroveTheme.colors.accent
    val faint = GroveTheme.colors.hairlineStrong
    val density = LocalDensity.current.density
    val strokeCb by rememberUpdatedState(onStroke)
    val doubleTapCb by rememberUpdatedState(onDoubleTap)
    val longPressCb by rememberUpdatedState(onLongPress)
    val view = LocalViewConfiguration.current
    val fade = GroveTheme.motion.slow
    val lastTap = remember { longArrayOf(0L) }

    Box(
        modifier.semantics {
            contentDescription = "Gesture area: draw a shape to open its app"
            onLongClick(label = "Moss settings") { longPressCb(); true }
        }.pointerInput(Unit) {
            kotlinx.coroutines.coroutineScope {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    launch { alpha.snapTo(1f) }
                    points.clear()
                    points.add(down.position)
                    var moved = false
                    var longPressed = false
                    while (true) {
                        // The window runs from the first touch: moves under the slop don't restart it.
                        val left = longPressLeft(down.uptimeMillis, currentEvent.changes.firstOrNull()?.uptimeMillis ?: down.uptimeMillis, view.longPressTimeoutMillis)
                        val wait = if (moved || longPressed) Long.MAX_VALUE else left.coerceAtLeast(1L)
                        val event = withTimeoutOrNull(wait) { awaitPointerEvent() }
                        if (event == null) {
                            // Held still past the long-press timeout: settings.
                            longPressed = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            longPressCb()
                            continue
                        }
                        val c = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (c.positionChange() != Offset.Zero) {
                            points.add(c.position)
                            if ((c.position - down.position).getDistance() > view.touchSlop) moved = true
                            c.consume()
                        }
                        if (!c.pressed) break
                    }
                    val stroke = points.map { Pt(it.x, it.y) }
                    val length = stroke.zipWithNext().sumOf { (a, b) -> Math.hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()) }
                    if (length >= MIN_STROKE_DP * density) {
                        // Without a visible trail, touch is the only feedback: a tick on a match, a
                        // buzz on a miss (audit F10).
                        val hit = strokeCb(stroke)
                        if (!feedback.showsName) haptics.performHapticFeedback(if (hit) HapticFeedbackType.Confirm else HapticFeedbackType.Reject)
                    } else if (!longPressed) {
                        val now = down.uptimeMillis
                        if (now - lastTap[0] < view.doubleTapTimeoutMillis) {
                            lastTap[0] = 0L
                            doubleTapCb()
                        } else {
                            lastTap[0] = now
                        }
                    }
                    launch {
                        alpha.animateTo(0f, tween(fade))
                        points.clear()
                    }
                }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (points.size > 1 && feedback.drawsTrail) {
                val path = Path().apply {
                    moveTo(points[0].x, points[0].y)
                    points.drop(1).forEach { lineTo(it.x, it.y) }
                }
                val (color, width) = if (feedback == GestureFeedback.FAINT) faint to 2.dp else ink to 6.dp
                drawPath(path, color.copy(alpha = alpha.value), style = Stroke(width.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        if (plate != null) {
            LaunchedEffect(plate) {
                delay(900)
                onPlateShown()
            }
            Text(
                plate,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp)
                    .background(MaterialTheme.colorScheme.inverseSurface, RoundedCornerShape(Radius.control))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}
