package nixconf.grove.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import nixconf.core.R as CoreR
import nixconf.core.ui.Border
import nixconf.core.ui.DangerButton
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InlineConfirm
import nixconf.core.ui.MenuItem
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.grove.Photo
import nixconf.grove.R
import kotlin.math.max
import kotlin.math.min

// The full-screen photo (mockup A "Full-screen photo, zoomed"): always dark, "2 of 3" with the
// entry's caption, swipe between photos, pinch or double-tap to zoom, the zoom level and a
// mini-map of where you are while zoomed, dots for the position. Pictures are decoded in
// memory only, one page at a time.

/** Pinch-zoom geometry, on one axis at a time; pure so it's tested on the JVM. */
object Zoom {
    const val MAX = 5f
    const val DOUBLE_TAP = 2.5f

    /** [iw] x [ih] fitted inside [cw] x [ch], keeping its aspect (ContentScale.Fit). */
    fun fit(cw: Float, ch: Float, iw: Float, ih: Float): Pair<Float, Float> {
        if (iw <= 0f || ih <= 0f) return 0f to 0f
        val s = min(cw / iw, ch / ih)
        return iw * s to ih * s
    }

    /** How far content [content] long, scaled by [scale] about the centre, may pan in [container]. */
    fun maxPan(container: Float, content: Float, scale: Float): Float = max(0f, (content * scale - container) / 2f)

    fun clampPan(pan: Float, container: Float, content: Float, scale: Float): Float {
        val m = maxPan(container, content, scale)
        return pan.coerceIn(-m, m)
    }

    /** The part of the content on screen, as 0..1 from its start (for the mini-map's frame). */
    fun visible(container: Float, content: Float, scale: Float, pan: Float): Pair<Float, Float> {
        if (content <= 0f || scale <= 0f) return 0f to 1f
        fun at(edge: Float) = ((edge - pan) / scale + content / 2f) / content
        return at(-container / 2f).coerceIn(0f, 1f) to at(container / 2f).coerceIn(0f, 1f)
    }
}

/**
 * [photos] full screen, starting at [start]. [caption] is the entry's line under "2 of 3", a
 * guessed written-on in it dashed at [captionGuess].
 * [load] decrypts and decodes one photo by id (null: it can't be shown); [thumb] is the strip's
 * thumbnail, shown until then and in the mini-map. With [onRemove], the overflow offers
 * "Remove photo" (confirmed first).
 */
@Composable
internal fun PhotoViewer(
    photos: List<Photo>,
    start: Int,
    caption: String?,
    captionGuess: IntRange? = null,
    load: suspend (String) -> ImageBitmap?,
    thumb: (String) -> Thumb,
    onClose: () -> Unit,
    onRemove: ((Photo) -> Unit)? = null,
) = AlwaysDark {
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (photos.size - 1).coerceAtLeast(0))) { photos.size }
    var zoomed by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    BackHandler { if (confirming) confirming = false else onClose() }
    LaunchedEffect(pager.currentPage) { confirming = false }
    val current = photos.getOrNull(pager.currentPage)

    Screen(
        topBar = {
            TopBar(
                if (photos.isEmpty()) "" else stringResource(R.string.diary_photo_of, pager.currentPage + 1, photos.size),
                nav = NavIcon.Close,
                navLabel = stringResource(R.string.diary_close),
                onNav = onClose,
                subtitle = caption,
                subtitleGuess = captionGuess,
                overflow = if (onRemove != null && current != null) {
                    listOf(MenuItem(stringResource(R.string.diary_photo_remove), CoreR.drawable.ic_delete, destructive = true) { confirming = true })
                } else {
                    emptyList()
                },
                overflowLabel = stringResource(R.string.diary_more_options),
            )
        },
        bottomBar = {
            if (confirming && current != null && onRemove != null) {
                InlineConfirm(
                    stringResource(R.string.diary_photo_remove_title),
                    Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.m),
                    body = stringResource(R.string.diary_photo_remove_body),
                    tone = Tone.Error,
                ) {
                    PaperButton(stringResource(R.string.diary_keep_it), onClick = { confirming = false })
                    DangerButton(stringResource(R.string.diary_remove), onClick = {
                        confirming = false
                        onRemove(current)
                    })
                }
            } else if (photos.size > 1) {
                Dots(photos.size, pager.currentPage)
            }
        },
        scroll = false,
    ) {
        HorizontalPager(
            pager,
            Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow),
            userScrollEnabled = !zoomed,
            key = { photos[it].id },
        ) { page ->
            val photo = photos[page]
            ZoomablePhoto(
                photo,
                load,
                thumb(photo.id),
                onZoomed = { if (page == pager.currentPage) zoomed = it },
            )
        }
    }
}

/** One photo: thumbnail first, then the full picture; pinch, pan and double-tap zoom. */
@Composable
private fun ZoomablePhoto(photo: Photo, load: suspend (String) -> ImageBitmap?, thumb: Thumb, onZoomed: (Boolean) -> Unit) {
    var full by remember(photo.id) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(photo.id) { mutableStateOf(false) }
    LaunchedEffect(photo.id) {
        val image = load(photo.id)
        if (image == null) failed = true else full = image
    }
    var scale by remember(photo.id) { mutableFloatStateOf(1f) }
    var panX by remember(photo.id) { mutableFloatStateOf(0f) }
    var panY by remember(photo.id) { mutableFloatStateOf(0f) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val image = full ?: (thumb as? Thumb.Ready)?.image
    // The picture's own aspect: from the photo's metadata, so thumbnail and full image line up.
    val (fw, fh) = Zoom.fit(box.width.toFloat(), box.height.toFloat(), photo.width.toFloat(), photo.height.toFloat())

    fun zoomBy(zoom: Float, pan: Offset) {
        scale = (scale * zoom).coerceIn(1f, Zoom.MAX)
        panX = Zoom.clampPan(panX + pan.x, box.width.toFloat(), fw, scale)
        panY = Zoom.clampPan(panY + pan.y, box.height.toFloat(), fh, scale)
        onZoomed(scale > 1.01f)
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { box = it }
            .pointerInput(photo.id) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1.01f) {
                        scale = 1f
                        panX = 0f
                        panY = 0f
                    } else {
                        scale = Zoom.DOUBLE_TAP
                    }
                    onZoomed(scale > 1.01f)
                })
            }
            .pointerInput(photo.id) {
                // Two fingers zoom; one finger pans only once zoomed, so at 100 % a swipe still
                // goes to the next photo (the pager gets what isn't consumed here).
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers > 1 || scale > 1.01f) {
                            zoomBy(event.calculateZoom(), event.calculatePan())
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when {
            image != null -> Image(
                image,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = panX
                    translationY = panY
                },
            )
            failed || thumb == Thumb.Broken -> StatusBlock(icon = CoreR.drawable.ic_broken_image, title = stringResource(R.string.diary_photo_cant_show))
            else -> CircularProgressIndicator(color = GroveTheme.colors.accent)
        }
        if (scale > 1.01f && image != null) {
            Text(
                stringResource(R.string.diary_photo_zoom, Math.round(scale * 100)),
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(Space.m)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(8.dp))
                    .border(Border.hairline, GroveTheme.colors.hairline, RoundedCornerShape(8.dp))
                    .padding(horizontal = Space.s, vertical = Space.xs),
                style = MaterialTheme.typography.labelMedium,
            )
            MiniMap(
                image,
                photo,
                Zoom.visible(box.width.toFloat(), fw, scale, panX),
                Zoom.visible(box.height.toFloat(), fh, scale, panY),
                Modifier.align(Alignment.BottomStart).padding(Space.m),
            )
        }
    }
}

/** The whole photo small, with an ink frame around the part on screen ([x], [y]: 0..1 spans). */
@Composable
private fun MiniMap(image: ImageBitmap, photo: Photo, x: Pair<Float, Float>, y: Pair<Float, Float>, modifier: Modifier) {
    val longEdge = 78.dp
    val portrait = photo.height >= photo.width
    val ratio = if (portrait) photo.width.toFloat() / photo.height.coerceAtLeast(1) else photo.height.toFloat() / photo.width.coerceAtLeast(1)
    val w = if (portrait) longEdge * ratio else longEdge
    val h = if (portrait) longEdge else longEdge * ratio
    val ink = GroveTheme.colors.accent
    val shape = RoundedCornerShape(4.dp)
    Box(modifier.size(w, h).clip(shape).border(BorderStroke(Border.hairline, GroveTheme.colors.hairlineStrong), shape)) {
        Image(image, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                ink,
                topLeft = Offset(x.first * size.width, y.first * size.height),
                size = Size((x.second - x.first) * size.width, (y.second - y.first) * size.height),
                style = Stroke(Border.focus.toPx()),
            )
        }
    }
}

/** Where you are among the photos: 8 dp dots, the current one in fg. */
@Composable
private fun Dots(count: Int, current: Int) {
    Row(
        Modifier.fillMaxWidth().height(36.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            Box(
                Modifier.size(8.dp).background(
                    if (i == current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceContainerHigh,
                    CircleShape,
                ),
            )
        }
    }
}
