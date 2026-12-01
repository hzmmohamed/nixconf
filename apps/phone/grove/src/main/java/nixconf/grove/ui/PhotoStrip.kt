package nixconf.grove.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import nixconf.core.R as CoreR
import nixconf.core.ui.Border
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.Radius
import nixconf.core.ui.Space
import nixconf.grove.Entry
import nixconf.grove.R

// Photos on an entry (mockup A, "Entry" and "Add photo"): a row of 72 x 100 tiles above the
// transcript, numbered when there are several, then a dashed Add tile. Tiles show
// thumbnails decoded in memory only; a listed photo whose file is missing or won't open (a
// rare rollback can leave one) is a quiet placeholder, never a crash.

/** One tile's picture: still decrypting, ready, or not showable (missing or unreadable file). */
@Immutable
sealed interface Thumb {
    data object Loading : Thumb

    data class Ready(val image: ImageBitmap) : Thumb

    data object Broken : Thumb
}

/** Photo tile corner: the mockups' 6 dp, between a chip's and a card's. */
internal val ThumbRadius = 6.dp

/**
 * [entry]'s photos in list order, then the Add tile (when [onAdd] is set; [addMenu] is drawn
 * anchored to it, e.g. [AddPhotoMenu]). [load] gives each photo's [Thumb] by id; [onOpen]
 * opens one full screen (null: the tiles only show, as in the typed wrap-up, which can't
 * decrypt). [busy] adds a spinner tile while new photos are being prepared.
 */
@Composable
internal fun PhotoStrip(
    entry: Entry,
    load: (String) -> Thumb,
    onAdd: (() -> Unit)?,
    onOpen: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    addMenu: @Composable () -> Unit = {},
) {
    val photos = entry.photos
    Row(
        modifier.horizontalScroll(rememberScrollState()).padding(start = Space.gutter, end = Space.gutter, bottom = Space.m),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        photos.forEachIndexed { i, photo ->
            val thumb = load(photo.id)
            val described = if (thumb is Thumb.Broken) {
                stringResource(R.string.diary_photo_unreadable, i + 1, photos.size)
            } else {
                stringResource(R.string.diary_photo_of, i + 1, photos.size)
            }
            PhotoTile(
                thumb,
                width = 72.dp,
                height = 100.dp,
                number = if (photos.size > 1) i + 1 else null,
                modifier = Modifier
                    .clip(RoundedCornerShape(ThumbRadius))
                    .then(if (onOpen != null) Modifier.clickable(role = Role.Image) { onOpen(photo.id) } else Modifier)
                    .semantics { contentDescription = described },
            )
        }
        if (busy) {
            Box(Modifier.size(72.dp, 100.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp), color = GroveTheme.colors.accent, strokeWidth = 2.dp)
            }
        }
        if (onAdd != null) {
            Box {
                AddTile(onAdd)
                addMenu()
            }
        }
    }
}

/**
 * One photo tile [width] x [height]: the picture cropped to fill, a hairline ring ([ring] in
 * its place: the ink when lifted or selected, `error` when not kept), and [number] in the
 * inversion badge at its start-bottom corner.
 */
@Composable
internal fun PhotoTile(
    thumb: Thumb,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
    number: Int? = null,
    ring: BorderStroke? = null,
) {
    val shape = RoundedCornerShape(ThumbRadius)
    Box(
        modifier
            .size(width, height)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(ring ?: BorderStroke(Border.hairline, GroveTheme.colors.hairline), shape),
        contentAlignment = Alignment.Center,
    ) {
        when (thumb) {
            is Thumb.Ready -> Image(thumb.image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Thumb.Broken -> Icon(
                painterResource(CoreR.drawable.ic_broken_image),
                contentDescription = null,
                tint = GroveTheme.colors.fgFaint,
                modifier = Modifier.size(minOf(width, height) / 3),
            )
            Thumb.Loading -> Unit
        }
        if (number != null) {
            Text(
                number.toString(),
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(3.dp)
                    .background(MaterialTheme.colorScheme.inverseSurface, RoundedCornerShape(5.dp))
                    .defaultMinSize(minWidth = 18.dp)
                    .padding(horizontal = Space.xs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                maxLines = 1,
            )
        }
    }
}

/** The dashed Add tile: plus and "Add" in fgMuted on a strong dashed outline. */
@Composable
private fun AddTile(onAdd: () -> Unit) {
    val dash = GroveTheme.colors.hairlineStrong
    Column(
        Modifier
            .size(72.dp, 100.dp)
            .clip(RoundedCornerShape(ThumbRadius))
            .dashedOutline(dash)
            .clickable(role = Role.Button, onClick = onAdd),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterVertically),
    ) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Icon(painterResource(CoreR.drawable.ic_add), contentDescription = null, tint = muted, modifier = Modifier.size(22.dp))
        Text(stringResource(R.string.diary_photo_add_tile), style = MaterialTheme.typography.labelMedium, color = muted)
    }
}

/** The 1.5 dp dashed outline of an empty slot (the mockups' `.dash`). */
internal fun Modifier.dashedOutline(color: Color, radius: Dp = ThumbRadius) = drawBehind {
    val w = 1.5.dp.toPx()
    drawRoundRect(
        color,
        topLeft = Offset(w / 2, w / 2),
        size = Size(size.width - w, size.height - w),
        cornerRadius = CornerRadius(radius.toPx()),
        style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
    )
}

/**
 * "Add photo": Camera or Gallery, in the paper menu (low surface, strong hairline, radius 12,
 * no shadow, like the top bar's overflow).
 */
@Composable
internal fun AddPhotoMenu(expanded: Boolean, onDismiss: () -> Unit, onCamera: () -> Unit, onGallery: () -> Unit) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(Radius.panel),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(Border.hairline, GroveTheme.colors.hairlineStrong),
    ) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        for ((label, icon, action) in listOf(
            Triple(R.string.diary_photo_camera, CoreR.drawable.ic_photo_camera, onCamera),
            Triple(R.string.diary_photo_gallery, CoreR.drawable.ic_photo_library, onGallery),
        )) {
            DropdownMenuItem(
                text = { Text(stringResource(label), style = MaterialTheme.typography.bodyLarge) },
                leadingIcon = { Icon(painterResource(icon), contentDescription = null, tint = muted, modifier = Modifier.size(20.dp)) },
                onClick = {
                    onDismiss()
                    action()
                },
            )
        }
    }
}
