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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.Radius
import nixconf.moss.model.BRIGHTNESS_FLICK_DP_S
import nixconf.moss.model.GestureFeedback
import nixconf.moss.model.MIN_STROKE_DP
import nixconf.moss.model.Pt
import nixconf.moss.model.Swipe
import nixconf.moss.model.brightnessAfter
import nixconf.moss.model.drawerPeek
import nixconf.moss.model.longPressLeft
import nixconf.moss.model.swipeOf

/** What home does with touches on its empty space (design/moss-drawer). */
class CanvasActions(
    /** A drawn shape; true when it matched and opened something. */
    val onStroke: (List<Pt>) -> Boolean,
    /** A straight vertical stroke: up opens the drawer, down the notification shade. */
    val onSwipe: (Swipe) -> Unit,
    /** While a stroke may still be a swipe up: how far the drawer follows it (0..1). */
    val onPeek: (Float) -> Unit,
    /** The stroke ended as something other than a swipe up: drop the peeking drawer. */
    val onPeekCancel: () -> Unit,
    val onDoubleTap: () -> Unit,
    val onLongPress: () -> Unit,
    /** Two fingers down: the brightness they start from, or null (not allowed: nothing happens). */
    val onBrightnessBegin: () -> Float?,
    val onBrightness: (Float) -> Unit,
    val onBrightnessEnd: () -> Unit,
    val onBrightnessAuto: () -> Unit,
)

private const val TOP = 0.995f

/**
 * Home's empty space, behind everything (only names and hints take taps). One finger: a straight
 * vertical stroke is a swipe (the drawer peeks while it goes up); anything else is a shape, drawn
 * as an ink trail per [feedback] and matched on release. Under 48 dp it's a tap: two make a
 * double tap (lock); a still hold opens settings. Two fingers: brightness follows them; a fast
 * flick up is max; a two-finger double tap gives back auto.
 */
@Composable
fun GestureCanvas(
    act: CanvasActions,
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
    val a by rememberUpdatedState(act)
    val fb by rememberUpdatedState(feedback)
    val view = LocalViewConfiguration.current
    val fade = GroveTheme.motion.slow
    val lastTap = remember { longArrayOf(0L) }
    val lastTwoTap = remember { longArrayOf(0L) }

    Box(
        modifier.semantics {
            contentDescription = "Home: swipe up for apps, down for notifications, draw a shape to open its app"
            onLongClick(label = "Moss settings") { a.onLongPress(); true }
            customActions = listOf(
                CustomAccessibilityAction("Apps") { a.onSwipe(Swipe.UP); true },
                CustomAccessibilityAction("Notifications") { a.onSwipe(Swipe.DOWN); true },
            )
        }.pointerInput(Unit) {
            kotlinx.coroutines.coroutineScope {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    launch { alpha.snapTo(1f) }
                    points.clear()
                    points.add(down.position)
                    var moved = false
                    var longPressed = false
                    var peeking = false
                    var two = false
                    val openPx = size.height * 0.5f
                    while (true) {
                        // The window runs from the first touch: moves under the slop don't restart it.
                        val left = longPressLeft(down.uptimeMillis, currentEvent.changes.firstOrNull()?.uptimeMillis ?: down.uptimeMillis, view.longPressTimeoutMillis)
                        val wait = if (moved || longPressed) Long.MAX_VALUE else left.coerceAtLeast(1L)
                        val event = withTimeoutOrNull(wait) { awaitPointerEvent() }
                        if (event == null) {
                            // Held still past the long-press timeout: settings.
                            longPressed = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            a.onLongPress()
                            continue
                        }
                        if (!longPressed && event.changes.count { it.pressed } >= 2) {
                            two = true
                            break
                        }
                        val c = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (c.positionChange() != Offset.Zero) {
                            points.add(c.position)
                            if ((c.position - down.position).getDistance() > view.touchSlop) moved = true
                            c.consume()
                            if (moved && !longPressed) {
                                val p = drawerPeek(points.map { Pt(it.x, it.y) }, openPx)
                                if (p > 0f || peeking) {
                                    peeking = p > 0f
                                    a.onPeek(p)
                                }
                            }
                        }
                        if (!c.pressed) break
                    }
                    if (two) {
                        points.clear()
                        if (peeking) a.onPeekCancel()
                        twoFingers(view.touchSlop, view.doubleTapTimeoutMillis, lastTwoTap, density, a) {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        }
                        return@awaitEachGesture
                    }
                    val stroke = points.map { Pt(it.x, it.y) }
                    val length = stroke.zipWithNext().sumOf { (p, q) -> Math.hypot((q.x - p.x).toDouble(), (q.y - p.y).toDouble()) }
                    val swipe = if (longPressed) null else swipeOf(stroke, density)
                    if (swipe != Swipe.UP && peeking) a.onPeekCancel()
                    if (swipe != null) {
                        points.clear()
                        a.onSwipe(swipe)
                    } else if (length >= MIN_STROKE_DP * density) {
                        // Without a visible trail, touch is the only feedback: a tick on a match, a
                        // buzz on a miss (audit F10).
                        val hit = a.onStroke(stroke)
                        if (!fb.showsName) haptics.performHapticFeedback(if (hit) HapticFeedbackType.Confirm else HapticFeedbackType.Reject)
                    } else if (!longPressed) {
                        val now = down.uptimeMillis
                        if (now - lastTap[0] < view.doubleTapTimeoutMillis) {
                            lastTap[0] = 0L
                            a.onDoubleTap()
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
                    .align(Alignment.Center)
                    .background(MaterialTheme.colorScheme.inverseSurface, RoundedCornerShape(Radius.control))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

private fun PointerEvent.centroidY(): Float? {
    val down = changes.filter { it.pressed }
    return if (down.isEmpty()) null else down.sumOf { it.position.y.toDouble() }.toFloat() / down.size
}

/** The rest of a gesture once a second finger landed: brightness follows the fingers' middle. */
private suspend fun AwaitPointerEventScope.twoFingers(
    slop: Float,
    doubleTapMs: Long,
    lastTwoTap: LongArray,
    density: Float,
    a: CanvasActions,
    onMax: () -> Unit,
) {
    val startY = currentEvent.centroidY() ?: return
    val startAt = currentEvent.changes.first().uptimeMillis
    val start = a.onBrightnessBegin()
    val tracker = VelocityTracker()
    var travelled = 0f
    var level = start ?: 0f
    var atMax = level >= TOP
    while (true) {
        val e = awaitPointerEvent()
        e.changes.forEach { it.consume() }
        // Ends when a finger lifts: the one left would jump the middle to wherever it is.
        if (e.changes.count { it.pressed } < 2) break
        val y = e.centroidY() ?: break
        tracker.addPosition(e.changes.first().uptimeMillis, Offset(0f, y))
        travelled = maxOf(travelled, abs(y - startY))
        if (start != null && travelled > slop) {
            level = brightnessAfter(start, y - startY, size.height.toFloat())
            a.onBrightness(level)
            if (level >= TOP && !atMax) onMax()
            atMax = level >= TOP
        }
    }
    val upAt = currentEvent.changes.first().uptimeMillis
    if (travelled <= slop) {
        // A two-finger tap; a second one soon after: auto-brightness.
        if (startAt - lastTwoTap[0] < doubleTapMs * 2) {
            lastTwoTap[0] = 0L
            a.onBrightnessAuto()
        } else {
            lastTwoTap[0] = upAt
        }
    } else if (start != null) {
        val v = runCatching { tracker.calculateVelocity().y }.getOrDefault(0f)
        if (v < -BRIGHTNESS_FLICK_DP_S * density && level < TOP) {
            a.onBrightness(1f)
            onMax()
        }
    }
    if (start != null) a.onBrightnessEnd()
}
