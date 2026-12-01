package nixconf.grove.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.provider.Settings
import android.util.Size
import android.view.OrientationEventListener
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.R as CoreR
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.InlineConfirm
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.PaperCircleButton
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.core.ui.TopBarAction
import nixconf.grove.DiaryLog
import nixconf.grove.PhotoSource
import nixconf.grove.Prepared
import nixconf.grove.R
import nixconf.grove.ShotTray
import nixconf.grove.captureRotation
import nixconf.grove.fullImage
import nixconf.grove.prepareFromCapture
import nixconf.grove.prepareFromUri
import nixconf.grove.thumbnail

// Grove's camera (mockup A, "Capture"): always dark; the viewfinder, a tray of shots (tap
// one to remove or retake it, hold and drag to reorder), then Gallery · shutter · the caller's
// primary action. Shots go from CameraX's in-memory JPEG (takePicture with an
// OnImageCapturedCallback, never to a file) through PhotoPrep into memory; the caller seals
// them. Nothing here touches the disk or the media store. Reused by the paper loop (Task 10)
// as its first step, with its own title and primary label ("Read aloud").

/** One kept shot: the prepared JPEG, where it came from, and its tray/strip thumbnail. In memory only. */
class Shot(val prepared: Prepared, val source: PhotoSource, val thumb: ImageBitmap?)

/** A place in the tray: a [Shot], or a capture that couldn't be kept (null: over the frame cap, or undecodable). */
private class Slot(val key: Long, val shot: Shot?)

/** Pages for the photo picker at once: generous for a notebook, small enough for memory. */
private const val GALLERY_MAX = 10

/**
 * The camera. [onShots] gets the kept shots in tray order when the primary button
 * ([primaryLabel], [primaryIcon]) is tapped; [onCancel] leaves with nothing (asking first if
 * there are shots). [title]/[subtitle] head the screen ("Add photo" · the entry's date;
 * "Photograph the page" · "Entry 4 · step 1 of 3"). [emptyCaption] sits next to the empty
 * slot. With [skipLabel], the empty screen's end action is that text button ("Skip") and calls
 * [onSkip]; the denied screen offers it too.
 */
@Composable
internal fun CameraScreen(
    onShots: (List<Shot>) -> Unit,
    onCancel: () -> Unit,
    title: String,
    subtitle: String? = null,
    primaryLabel: String = stringResource(R.string.diary_camera_add),
    primaryIcon: Int? = null,
    emptyCaption: String = stringResource(R.string.diary_camera_caption),
    skipLabel: String? = null,
    onSkip: () -> Unit = {},
    /** Under the top bar: the paper loop's capture chips (quiet, airplane, Wi-Fi). */
    chips: (@Composable () -> Unit)? = null,
) = AlwaysDark {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tray by remember { mutableStateOf(ShotTray<Slot>()) }
    var nextKey by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var shotFailed by remember { mutableStateOf(false) }
    var reviewing by remember { mutableStateOf<Long?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var hasFlash by remember { mutableStateOf(false) }
    var flash by rememberSaveable { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }

    fun granted() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        allowed = ok
        asked = true
    }
    // The prompt on the first photo; after that only the denied screen's "Allow camera" asks.
    LaunchedEffect(Unit) { if (!allowed && !asked) askCamera.launch(Manifest.permission.CAMERA) }
    // Granted (or revoked) in system Settings while away.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = granted() }

    fun accept(shot: Shot?) {
        tray = tray.add(Slot(nextKey++, shot))
    }

    val capture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            // Near PhotoPrep's 3000 px long edge (the closest size at or above it), so a
            // 50 MP sensor doesn't hand over a 50 MP frame only to be shrunk.
            .setResolutionSelector(captureResolution)
            .setJpegQuality(95)
            .build()
    }
    LaunchedEffect(flash) { capture.flashMode = flash }
    CaptureFollowsHand(capture)

    fun shoot() {
        if (busy) return
        busy = true
        shotFailed = false
        // The callback runs on a background executor: the bytes are read, the frame closed,
        // and the shot prepared there, off the main thread. Then back to the tray.
        capture.takePicture(
            Dispatchers.Default.asExecutor(),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    // Anything unexpected here is a shot not kept, never a crash or a stuck shutter.
                    val shot = try {
                        prepareFromCapture(image)?.let { Shot(it, PhotoSource.camera, thumbnail(it.jpeg)?.asImageBitmap()) }
                    } catch (e: Exception) {
                        DiaryLog.w("capture not kept: ${e.javaClass.simpleName}")
                        image.close()
                        null
                    }
                    scope.launch {
                        busy = false
                        accept(shot)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    DiaryLog.w("capture failed: ${exception.imageCaptureError}")
                    scope.launch {
                        busy = false
                        shotFailed = true
                    }
                }
            },
        )
    }

    // The system photo picker: no permission, and Grove only ever sees the picked ones.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(GALLERY_MAX)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val shots = withContext(Dispatchers.Default) { uris.map { galleryShot(context, it) } }
            shots.forEach(::accept)
            busy = false
        }
    }
    fun openGallery() = pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    val slots = tray.shots
    val kept = slots.mapNotNull { it.shot }
    val bad = slots.indexOfFirst { it.shot == null }
    fun leave() {
        if (slots.isNotEmpty()) confirmLeave = true else onCancel()
    }

    BackHandler {
        when {
            reviewing != null -> reviewing = null
            tray.retaking != null -> tray = tray.cancelRetake()
            confirmLeave -> confirmLeave = false
            else -> leave()
        }
    }

    val reviewIndex = slots.indexOfFirst { it.key == reviewing }
    if (reviewIndex >= 0) {
        ReviewShot(
            slots[reviewIndex],
            reviewIndex,
            slots.size,
            subtitle,
            onBack = { reviewing = null },
            onRemove = {
                tray = tray.remove(reviewIndex)
                reviewing = null
            },
            onRetake = {
                tray = tray.retake(reviewIndex)
                reviewing = null
            },
        )
        return@AlwaysDark
    }

    val retaking = tray.retaking
    Screen(
        topBar = {
            TopBar(
                title,
                nav = if (retaking != null) NavIcon.Back else NavIcon.Close,
                navLabel = stringResource(if (retaking != null) R.string.diary_back else R.string.diary_close),
                onNav = { if (retaking != null) tray = tray.cancelRetake() else leave() },
                subtitle = if (retaking != null) stringResource(R.string.diary_camera_retaking, retaking + 1) else subtitle,
                actions = if (allowed && hasFlash && !unavailable) listOf(flashAction(flash) { flash = nextFlash(flash) }) else emptyList(),
            )
        },
        scroll = false,
    ) {
        chips?.invoke()
        Box(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
            when {
                unavailable -> CameraStatus(
                    icon = CoreR.drawable.ic_no_photography,
                    title = stringResource(R.string.diary_camera_unavailable),
                    body = stringResource(R.string.diary_camera_unavailable_body),
                ) {
                    PaperButton(stringResource(R.string.diary_camera_pick_gallery), onClick = ::openGallery, icon = CoreR.drawable.ic_photo_library)
                    if (skipLabel != null && slots.isEmpty()) QuietButton(skipLabel, onClick = onSkip)
                }
                allowed -> Viewfinder(capture, onBound = { hasFlash = it }, onUnavailable = { unavailable = true })
                asked -> CameraStatus(
                    icon = CoreR.drawable.ic_no_photography,
                    title = stringResource(R.string.diary_camera_needed),
                    body = stringResource(R.string.diary_camera_needed_body),
                ) {
                    InkButton(stringResource(R.string.diary_camera_allow), onClick = { allowCamera(context, askCamera::launch) })
                    PaperButton(stringResource(R.string.diary_camera_pick_gallery), onClick = ::openGallery, icon = CoreR.drawable.ic_photo_library)
                    if (skipLabel != null && slots.isEmpty()) QuietButton(skipLabel, onClick = onSkip)
                }
                else -> Unit // the prompt is up
            }
            val banner = when {
                shotFailed -> stringResource(R.string.diary_camera_failed)
                bad >= 0 -> stringResource(R.string.diary_camera_too_big, bad + 1)
                else -> null
            }
            if (banner != null) {
                Banner(
                    banner,
                    Tone.Error,
                    Modifier.align(Alignment.TopCenter).padding(Space.gutter).background(MaterialTheme.colorScheme.surface),
                )
            }
            if (confirmLeave) {
                InlineConfirm(
                    pluralStringResource(R.plurals.diary_camera_discard, slots.size, slots.size),
                    Modifier.align(Alignment.BottomCenter).padding(Space.gutter).background(MaterialTheme.colorScheme.surface),
                ) {
                    QuietButton(stringResource(R.string.diary_discard), onClick = onCancel, destructive = true)
                    InkButton(stringResource(R.string.diary_camera_keep_them), onClick = { confirmLeave = false })
                }
            }
        }
        val showControls = (allowed && !unavailable) || slots.isNotEmpty()
        if (showControls) {
            HorizontalDivider(thickness = Border.hairline, color = GroveTheme.colors.hairline)
            Tray(
                slots,
                retaking,
                caption = when {
                    slots.isEmpty() -> emptyCaption
                    bad >= 0 -> stringResource(R.string.diary_camera_tap_to_retake, bad + 1)
                    slots.size > 1 -> stringResource(R.string.diary_camera_hint)
                    else -> null
                },
                onOpen = { reviewing = it },
                onMove = { from, to -> tray = tray.move(from, to) },
            )
            Row(
                Modifier.fillMaxWidth().height(112.dp).padding(start = Space.xl, end = Space.l),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                LabelledCircle(CoreR.drawable.ic_photo_library, stringResource(R.string.diary_photo_gallery), ::openGallery)
                Shutter(enabled = allowed && !unavailable && !busy, onClick = ::shoot)
                Box(Modifier.widthIn(min = 64.dp), contentAlignment = Alignment.CenterEnd) {
                    when {
                        kept.isNotEmpty() -> PaperButton(primaryLabel, onClick = { onShots(kept) }, icon = primaryIcon, enabled = !busy)
                        skipLabel != null -> QuietButton(skipLabel, onClick = onSkip)
                    }
                }
            }
        }
    }
}

private val captureResolution: ResolutionSelector = ResolutionSelector.Builder()
    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
    .setResolutionStrategy(ResolutionStrategy(Size(3000, 2250), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
    .build()

/** A picked photo, prepared like a capture (EXIF dropped, at most 3000 px, under the frame cap). */
internal fun galleryShot(context: Context, uri: Uri): Shot? =
    prepareFromUri(context.contentResolver, uri)?.let { Shot(it, PhotoSource.gallery, thumbnail(it.jpeg)?.asImageBitmap()) }

private fun nextFlash(mode: Int) = when (mode) {
    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
    else -> ImageCapture.FLASH_MODE_OFF
}

@Composable
private fun flashAction(mode: Int, onClick: () -> Unit): TopBarAction = when (mode) {
    ImageCapture.FLASH_MODE_AUTO -> TopBarAction(CoreR.drawable.ic_flash_auto, stringResource(R.string.diary_camera_flash_auto), onClick = onClick)
    ImageCapture.FLASH_MODE_ON -> TopBarAction(CoreR.drawable.ic_flash_on, stringResource(R.string.diary_camera_flash_on), onClick = onClick)
    else -> TopBarAction(CoreR.drawable.ic_flash_off, stringResource(R.string.diary_camera_flash_off), onClick = onClick)
}

/** "Allow camera": the prompt while Android will still show it, else the app's settings page. */
private fun allowCamera(context: Context, ask: (String) -> Unit) {
    val activity = context.findActivity()
    if (activity != null && activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
        ask(Manifest.permission.CAMERA)
    } else {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
        )
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Keeps the screen's orientation where it is while the camera is up (rotating would recreate
 * the activity and drop the tray, which lives in memory only), and turns the shots with the
 * hand instead ([captureRotation]).
 */
@Composable
private fun CaptureFollowsHand(capture: ImageCapture) {
    val context = LocalContext.current
    DisposableEffect(capture) {
        val activity = context.findActivity()
        val before = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                // Flat on the table (pointing down at a page) reports unknown: keep the last.
                if (orientation != ORIENTATION_UNKNOWN) capture.targetRotation = captureRotation(orientation)
            }
        }
        listener.enable()
        onDispose {
            listener.disable()
            if (before != null) activity.requestedOrientation = before
        }
    }
}

/**
 * The viewfinder: a PreviewView fitted (not cropped: what shows is what is kept, 4:3 like the
 * capture) and bound with [capture] to the lifecycle while composed. [onBound] says whether
 * the camera has a flash; a camera that can't be opened is [onUnavailable].
 */
@Composable
private fun Viewfinder(capture: ImageCapture, onBound: (hasFlash: Boolean) -> Unit, onUnavailable: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val bound by rememberUpdatedState(onBound)
    val failed by rememberUpdatedState(onUnavailable)
    val view = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    LaunchedEffect(capture, owner) {
        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
            .build()
        val provider = try {
            ProcessCameraProvider.awaitInstance(context).also { p ->
                preview.setSurfaceProvider(view.surfaceProvider)
                val camera = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                bound(camera.cameraInfo.hasFlashUnit())
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            DiaryLog.w("camera unavailable: ${e.javaClass.simpleName}")
            failed()
            return@LaunchedEffect
        }
        try {
            awaitCancellation()
        } finally {
            provider.unbind(preview, capture)
        }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}

/** The shutter: a 72 dp ring in fg around the ink disc; faint while a shot is being kept. */
@Composable
private fun Shutter(enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.diary_camera_shutter)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(3.dp, MaterialTheme.colorScheme.onSurface),
        modifier = Modifier.size(72.dp).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(58.dp)
                    .background(if (enabled) GroveTheme.colors.accent else MaterialTheme.colorScheme.surfaceContainer, CircleShape),
            )
        }
    }
}

/** A 48 dp paper circle with its caption under it (Gallery). */
@Composable
private fun LabelledCircle(icon: Int, label: String, onClick: () -> Unit) {
    Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        PaperCircleButton(icon, label, onClick, size = 48.dp)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** The camera's empty, denied and unavailable states: a [StatusBlock] centred over the dark. */
@Composable
private fun CameraStatus(icon: Int, title: String, body: String, actions: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        StatusBlock(icon = icon, title = title, body = body) { actions() }
    }
}

/**
 * The tray: 52 x 72 shots, numbered, then [caption]. Tap one to review it; hold and drag to
 * move it (the order is the caller's only when the finger lifts); TalkBack gets "Move
 * earlier/later" actions instead. The slot being retaken is ringed in ink; one that couldn't
 * be kept in `error`. Empty, it is one outlined slot.
 */
@Composable
private fun Tray(slots: List<Slot>, retaking: Int?, caption: String?, onOpen: (Long) -> Unit, onMove: (Int, Int) -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val step = with(LocalDensity.current) { (52.dp + 10.dp).toPx() }
    var order by remember { mutableStateOf<List<Long>>(emptyList()) }
    var dragged by remember { mutableStateOf<Long?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val current by rememberUpdatedState(slots)
    val move by rememberUpdatedState(onMove)
    val shown = if (dragged != null) order.mapNotNull { k -> slots.find { it.key == k } } else slots

    fun dragBy(key: Long, dx: Float) {
        offset += if (rtl) -dx else dx
        while (true) {
            val i = order.indexOf(key)
            val next = DragReorder.step(i, offset, sizeBefore = if (i > 0) step else null, sizeAfter = if (i < order.lastIndex) step else null)
            if (next.index == i) break
            order = order.toMutableList().apply { add(next.index, removeAt(i)) }
            offset = next.offset
        }
    }

    fun endDrag(key: Long) {
        val from = current.indexOfFirst { it.key == key }
        val to = order.indexOf(key)
        dragged = null
        offset = 0f
        if (from >= 0 && to >= 0 && from != to) move(from, to)
    }

    val earlier = stringResource(R.string.diary_camera_move_earlier)
    val later = stringResource(R.string.diary_camera_move_later)
    Row(
        Modifier
            .fillMaxWidth()
            .height(96.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Space.l),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (slots.isEmpty()) {
            Box(Modifier.size(52.dp, 72.dp).dashedOutline(GroveTheme.colors.hairlineStrong))
        }
        shown.forEachIndexed { index, slot ->
            key(slot.key) {
                val lifted = dragged == slot.key
                val described = if (slot.shot == null) {
                    stringResource(R.string.diary_camera_shot_bad, index + 1)
                } else {
                    stringResource(R.string.diary_camera_shot, index + 1)
                }
                val ring = when {
                    slot.shot == null -> BorderStroke(Border.focus, MaterialTheme.colorScheme.error)
                    lifted || retaking == index -> BorderStroke(Border.focus, GroveTheme.colors.accent)
                    else -> null
                }
                PhotoTile(
                    slot.shot?.thumb?.let { Thumb.Ready(it) } ?: if (slot.shot == null) Thumb.Broken else Thumb.Loading,
                    width = 52.dp,
                    height = 72.dp,
                    number = index + 1,
                    ring = ring,
                    modifier = Modifier
                        .zIndex(if (lifted) 1f else 0f)
                        .graphicsLayer {
                            if (lifted) {
                                translationX = if (rtl) -offset else offset
                                translationY = -10.dp.toPx()
                                rotationZ = -3f
                            }
                        }
                        .pointerInput(slot.key) { detectTapGestures(onTap = { onOpen(slot.key) }) }
                        .pointerInput(slot.key) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    order = current.map { it.key }
                                    offset = 0f
                                    dragged = slot.key
                                },
                                onDragEnd = { endDrag(slot.key) },
                                onDragCancel = { endDrag(slot.key) },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragBy(slot.key, amount.x)
                                },
                            )
                        }
                        .semantics {
                            contentDescription = described
                            role = Role.Button
                            onClick(action = { onOpen(slot.key); true })
                            customActions = buildList {
                                if (index > 0) add(CustomAccessibilityAction(earlier) { move(index, index - 1); true })
                                if (index < slots.lastIndex) add(CustomAccessibilityAction(later) { move(index, index + 1); true })
                            }
                        },
                )
            }
        }
        if (caption != null) {
            Text(
                caption,
                Modifier.width(220.dp).padding(start = Space.xs),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * One shot, big (mockup A "Retake / remove one"): back, "Photo 2 of 3", then Remove · Retake
 * · Keep. A shot that couldn't be kept says why and offers Remove and Retake only.
 */
@Composable
private fun ReviewShot(
    slot: Slot,
    index: Int,
    count: Int,
    subtitle: String?,
    onBack: () -> Unit,
    onRemove: () -> Unit,
    onRetake: () -> Unit,
) {
    val shot = slot.shot
    var full by remember(slot.key) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(slot.key) {
        if (shot != null) full = withContext(Dispatchers.Default) { fullImage(shot.prepared.jpeg)?.asImageBitmap() }
    }
    Screen(
        topBar = {
            TopBar(
                stringResource(R.string.diary_camera_shot_of, index + 1, count),
                nav = NavIcon.Back,
                navLabel = stringResource(R.string.diary_back),
                onNav = onBack,
                subtitle = subtitle,
            )
        },
        bottomBar = {
            Column {
                HorizontalDivider(thickness = Border.hairline, color = GroveTheme.colors.hairline)
                Row(
                    Modifier.fillMaxWidth().height(96.dp).padding(horizontal = Space.l),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    QuietButton(stringResource(R.string.diary_remove), onClick = onRemove, icon = CoreR.drawable.ic_delete, destructive = true)
                    PaperButton(stringResource(R.string.diary_camera_retake), onClick = onRetake, icon = CoreR.drawable.ic_refresh)
                    if (shot != null) InkButton(stringResource(R.string.diary_camera_keep), onClick = onBack) else Spacer(Modifier.width(Space.s))
                }
            }
        },
        scroll = false,
    ) {
        Box(
            Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(Space.l),
            contentAlignment = Alignment.Center,
        ) {
            val image = full ?: shot?.thumb
            when {
                shot == null -> StatusBlock(
                    icon = CoreR.drawable.ic_warning,
                    title = stringResource(R.string.diary_camera_shot_bad, index + 1),
                    body = stringResource(R.string.diary_camera_too_big, index + 1),
                )
                image != null -> Image(
                    image,
                    contentDescription = stringResource(R.string.diary_camera_shot_of, index + 1, count),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(ThumbRadius)),
                )
            }
        }
    }
}

/**
 * [content] in Grove's dark palette whatever the system's mode (the camera and the photo
 * viewer: a photo reads best on dark, and the viewfinder's surround shouldn't glare). The
 * theme's colours are read from a night-mode copy of the resources; everything inside still
 * gets the real context. System bar icons go light while it is shown.
 */
@Composable
internal fun AlwaysDark(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val night = remember(context, configuration) {
        val c = Configuration(configuration)
        c.uiMode = (c.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        context.createConfigurationContext(c)
    }
    val view = LocalView.current
    DisposableEffect(view) {
        val window = context.findActivity()?.window
        val bars = window?.let { WindowInsetsControllerCompat(it, view) }
        val status = bars?.isAppearanceLightStatusBars
        val navigation = bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            if (status != null) bars.isAppearanceLightStatusBars = status
            if (navigation != null) bars.isAppearanceLightNavigationBars = navigation
        }
    }
    val resources = LocalResources.current
    CompositionLocalProvider(LocalContext provides night, LocalResources provides night.resources) {
        GroveTheme {
            CompositionLocalProvider(LocalContext provides context, LocalResources provides resources) { content() }
        }
    }
}
