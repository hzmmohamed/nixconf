package nixconf.moss.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.Radius
import nixconf.core.ui.Sizes
import nixconf.moss.Snack
import nixconf.moss.model.Entry
import nixconf.moss.model.GestureFeedback
import nixconf.moss.model.Hint
import nixconf.moss.model.HumanLine
import nixconf.moss.model.Hit
import nixconf.moss.model.Kind
import nixconf.moss.model.MediaAction
import nixconf.moss.model.Pt
import nixconf.moss.model.Swipe
import nixconf.moss.model.Tone
import nixconf.moss.model.Track
import nixconf.moss.model.kindLabel
import nixconf.moss.model.sectionOf

/** Everything home draws; previews build it from fixtures. */
data class HomeUi(
    val clock: Pair<String, String>?,
    val hints: List<Hint>,
    val favourites: List<Entry>,
    val query: String,
    /** The drawer is open (or opening). */
    val searching: Boolean,
    val hits: List<Hit>,
    val plate: String?,
    val feedback: GestureFeedback = GestureFeedback.HIDDEN,
    val armed: String? = null,
    val snack: Snack? = null,
    val isHome: Boolean = true,
    val full: Boolean = false,
    /** The drawer's A–Z list. */
    val drawerApps: List<Entry> = emptyList(),
    val searchHint: String = "Search apps",
    /** The brightness level while it shows (two-finger slide, `sun`), else null. */
    val brightness: Float? = null,
    val brightnessText: String = "",
    /** Now playing (15C), null when nothing plays or access is off. */
    val nowPlaying: Track? = null,
    /** The one muted line above the favourites (design/moss-ambient 18A). */
    val human: HumanLine? = null,
    /** The clock line's one suffix (event, sunset, alarm); shows without the clock too. */
    val suffix: String? = null,
    /** "19° clear" after the date (19B). */
    val clockWeather: String? = null,
    /** The paper's tone by the sun (21A); null = flat paper. */
    val paper: Color? = null,
    /** Typed `w` / `sun`: an inline answer above the results. */
    val answer: String? = null,
)

/** What home does when touched. */
data class HomeActions(
    val onQuery: (String) -> Unit = {},
    /** Open (true) or close (false, clearing the query) the drawer. */
    val onSearch: (Boolean) -> Unit = {},
    val onOpen: (Entry) -> Unit = {},
    val onHintTap: () -> Unit = {},
    val onHint: (Hint) -> Unit = {},
    val onClock: () -> Unit = {},
    val onSwipeDown: () -> Unit = {},
    val onDrawerOpened: () -> Unit = {},
    val onStroke: (List<Pt>, Float) -> Boolean = { _, _ -> false },
    val onLongPress: () -> Unit = {},
    val onDoubleTap: () -> Unit = {},
    val onPlateShown: () -> Unit = {},
    val onBrightnessBegin: () -> Float? = { null },
    val onBrightness: (Float) -> Unit = {},
    val onBrightnessEnd: () -> Unit = {},
    val onBrightnessAuto: () -> Unit = {},
    val onFavourite: (String) -> Unit = {},
    val onMove: (String, Int) -> Unit = { _, _ -> },
    val onHide: (String) -> Unit = {},
    val onInfo: (Entry) -> Unit = {},
    val onAlias: (Entry) -> Unit = {},
    val onReplace: (Entry) -> Unit = {},
    val onManage: () -> Unit = {},
    val onBecomeHome: () -> Unit = {},
    val isFavourite: (String) -> Boolean = { false },
    val onSnackAction: () -> Unit = {},
    val onMedia: (MediaAction) -> Unit = {},
    val onHuman: () -> Unit = {},
    val onHumanRest: () -> Unit = {},
    val onSuffix: () -> Unit = {},
)

/** The drawer's settle: soft, barely any overshoot. */
private val settle: AnimationSpec<Float> = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)

/** Insets for home itself: the keyboard belongs to the drawer, so home doesn't move with it. */
private val homeInsets @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/**
 * Home (design/moss decisions 1D + 2B, design/moss-drawer 10A–12A): the top band, favourites,
 * and the whole screen behind them for gestures (swipe up: the drawer; swipe down: notifications;
 * shapes; two fingers: brightness). Only names, hints and the clock take taps.
 */
@Composable
fun HomeScreen(ui: HomeUi, act: HomeActions, modifier: Modifier = Modifier, backdrop: @Composable () -> Unit = {}) {
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    // 0 = closed, 1 = open; follows the finger while a swipe up is in progress.
    val drawer = remember { Animatable(if (ui.searching) 1f else 0f) }
    LaunchedEffect(ui.searching) {
        drawer.animateTo(if (ui.searching) 1f else 0f, settle)
        if (ui.searching) act.onDrawerOpened()
    }
    val canvas = CanvasActions(
        onStroke = { act.onStroke(it, density) },
        onSwipe = { s ->
            when (s) {
                Swipe.UP -> if (ui.searching) scope.launch { drawer.animateTo(1f, settle) } else act.onSearch(true)
                Swipe.DOWN -> act.onSwipeDown()
            }
        },
        onPeek = { p -> scope.launch { drawer.snapTo(p) } },
        onPeekCancel = { scope.launch { drawer.animateTo(0f, settle) } },
        onDoubleTap = act.onDoubleTap,
        onLongPress = act.onLongPress,
        onBrightnessBegin = act.onBrightnessBegin,
        onBrightness = act.onBrightness,
        onBrightnessEnd = act.onBrightnessEnd,
        onBrightnessAuto = act.onBrightnessAuto,
    )
    val showDrawer by remember { derivedStateOf { drawer.value > 0f } }
    BoxWithConstraints(modifier.fillMaxSize().background(ui.paper ?: MaterialTheme.colorScheme.surface)) {
        val heightPx = constraints.maxHeight.toFloat()
        backdrop()
        GestureCanvas(canvas, ui.plate, act.onPlateShown, Modifier.fillMaxSize(), ui.feedback)
        Column(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - 0.9f * drawer.value }.windowInsetsPadding(homeInsets)) {
            TopBand(ui, act)
            if (!ui.isHome) NotHome(act.onBecomeHome)
            Spacer(Modifier.weight(1f))
            ui.human?.let { HumanLineRow(it, act.onHuman, act.onHumanRest) }
            Favourites(ui, act)
            // 15C: now playing sits where the type box was, under the favourites; only its
            // controls take taps, so swipes still start around it.
            ui.nowPlaying?.let {
                Spacer(Modifier.height(16.dp))
                NowPlayingStrip(it, act.onMedia)
            }
            // Thumb room: the bottom strip takes swipes, as the type box no longer sits there.
            Spacer(Modifier.height(if (ui.nowPlaying != null) 40.dp else 72.dp))
        }
        BrightnessRail(ui.brightness, ui.brightnessText)
        if (showDrawer || ui.searching) Drawer(ui, act, drawer, heightPx)
        ui.snack?.let {
            Box(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 8.dp)) {
                SnackLine(it, act.onSnackAction)
            }
        }
    }
}

/**
 * The human line (18A): one muted 14 sp line above the favourites, one thing at a time. Tap
 * acts; a sideways swipe says "not today". Warning colour only on a severe dust or heat day.
 */
@Composable
private fun HumanLineRow(h: HumanLine, onTap: () -> Unit, onRest: () -> Unit) {
    val density = LocalDensity.current.density
    var dx by remember(h) { mutableStateOf(0f) }
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.touch)
            .padding(horizontal = 24.dp)
            .offset { IntOffset(dx.roundToInt(), 0) }
            .graphicsLayer { alpha = 1f - (kotlin.math.abs(dx) / (160f * density)).coerceIn(0f, 0.8f) }
            .draggable(
                orientation = Orientation.Horizontal,
                state = rememberDraggableState { dx += it },
                onDragStopped = {
                    if (kotlin.math.abs(dx) > 72 * density) onRest()
                    dx = 0f
                },
            )
            .clickable(onClickLabel = "Open", onClick = onTap)
            .semantics {
                customActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction("Not today") { onRest(); true })
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            h.text,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
            color = if (h.warning) GroveTheme.colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun NotHome(onFix: () -> Unit) {
    Text(
        "Moss isn't the home app · tap to fix",
        style = MossType.hint,
        color = GroveTheme.colors.warning,
        modifier = Modifier.padding(horizontal = 24.dp).clickable(onClick = onFix).padding(vertical = 8.dp),
    )
}

private fun toneWord(t: Tone) = when (t) {
    Tone.MUTED -> "note"
    Tone.WARNING -> "warning"
    Tone.ERROR -> "problem"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopBand(ui: HomeUi, act: HomeActions) {
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 12.dp)) {
        Column(Modifier.weight(1f)) {
            ui.clock?.let { (time, date) ->
                Column(Modifier.clickable(onClickLabel = "Alarms", onClick = act.onClock)) {
                    Text(time, style = MossType.clock)
                    Text(
                        listOfNotNull(date, ui.clockWeather).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            ui.suffix?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.heightIn(min = 32.dp).clickable(onClickLabel = "Day", onClick = act.onSuffix).padding(vertical = 6.dp),
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            ui.hints.forEach { h ->
                Box(
                    Modifier
                        .heightIn(min = 32.dp)
                        .combinedClickable(
                            onClickLabel = "Devices",
                            onLongClickLabel = "Open",
                            onClick = act.onHintTap,
                            onLongClick = { act.onHint(h) },
                        )
                        .semantics { stateDescription = toneWord(h.tone) },
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        buildAnnotatedString {
                            h.strong?.let { withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(it) } }
                            append(h.text)
                        },
                        style = MossType.hint,
                        color = toneColor(h.tone),
                    )
                }
            }
        }
    }
}

/** A long-press menu for an entry, the same on home and in the drawer (decision 6C). */
private fun entryMenu(e: Entry, onHome: Boolean, index: Int, count: Int, ui: HomeUi, act: HomeActions): List<Pair<String, () -> Unit>> = buildList {
    if (onHome) {
        if (index > 0) add("Move up" to { act.onMove(e.id, -1) })
        if (index < count - 1) add("Move down" to { act.onMove(e.id, 1) })
        add("Remove from home" to { act.onFavourite(e.id) })
    } else if (act.isFavourite(e.id)) {
        add("Remove from home" to { act.onFavourite(e.id) })
    } else if (ui.full) {
        add("Replace on home…" to { act.onReplace(e) })
    } else {
        add("Add to home" to { act.onFavourite(e.id) })
    }
    if (e.kind == Kind.APP) {
        add("Alias…" to { act.onAlias(e) })
        add("App info" to { act.onInfo(e) })
        if (!onHome) add("Hide" to { act.onHide(e.id) })
    }
    add("Manage apps…" to act.onManage)
}

/** Home's names. Only the name is the target, so the rest of each line takes swipes (design/moss-drawer). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Favourites(ui: HomeUi, act: HomeActions) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        if (ui.favourites.isEmpty()) {
            // First run: say what to do instead of a blank page (audit F12).
            Text("Swipe up to find an app.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Long-press one to keep it here.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ui.favourites.forEachIndexed { i, e ->
            var menu by remember { mutableStateOf(false) }
            Box {
                Text(
                    e.label,
                    style = MossType.favourite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .heightIn(min = Sizes.touch)
                        .combinedClickable(onLongClickLabel = "More actions", onClick = { act.onOpen(e) }, onLongClick = { menu = true })
                        .padding(vertical = 10.dp),
                )
                PaperMenu(menu, { menu = false }, entryMenu(e, true, i, ui.favourites.size, ui, act))
            }
        }
    }
}

@Composable
fun PaperMenu(open: Boolean, onDismiss: () -> Unit, items: List<Pair<String, () -> Unit>>) {
    DropdownMenu(
        expanded = open,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(Radius.panel),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, GroveTheme.colors.hairlineStrong),
    ) {
        items.forEach { (label, action) ->
            DropdownMenuItem(text = { Text(label) }, onClick = {
                onDismiss()
                action()
            })
        }
    }
}

/**
 * The drawer (10A): search on top with the keyboard, the A–Z list (or the hits) under it. It
 * slides up over home; a drag down at the top of the list or on the search band brings it back
 * down, a short one springs it open again. Scrolling the list hides the keyboard.
 */
@Composable
private fun Drawer(ui: HomeUi, act: HomeActions, drawer: Animatable<Float, AnimationVector1D>, heightPx: Float) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(ui.searching) {
        if (ui.searching) {
            // The keyboard once the drawer has landed, not while it moves.
            snapshotFlow { drawer.value }.first { it >= 0.98f }
            focus.requestFocus()
            keyboard?.show()
        } else {
            keyboard?.hide()
            focusManager.clearFocus()
        }
    }
    val moveBy: (Float) -> Unit = { dy -> scope.launch { drawer.snapTo((drawer.value - dy / heightPx).coerceIn(0f, 1f)) } }
    val release: (Float) -> Unit = { vy ->
        if (vy > 1200f * density || drawer.value < 0.75f) {
            if (ui.searching) act.onSearch(false) else scope.launch { drawer.animateTo(0f, settle) }
        } else {
            scope.launch { drawer.animateTo(1f, settle) }
        }
    }
    val connection = remember(heightPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) keyboard?.hide()
                // Pulled partly down: an upward drag raises the drawer before it scrolls the list.
                if (available.y < 0f && drawer.value < 1f) {
                    moveBy(available.y)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                // At the top of the list a drag down moves the drawer.
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    moveBy(available.y)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (drawer.value < 1f) {
                    release(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }
    Column(
        Modifier
            .fillMaxSize()
            .offset { IntOffset(0, ((1f - drawer.value) * heightPx).roundToInt()) }
            .background(MaterialTheme.colorScheme.surface)
            // Taps on the drawer's empty space stay in the drawer, not on home behind it.
            .pointerInput(Unit) { detectTapGestures { } }
            .semantics { paneTitle = "Apps" }
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(
            Modifier.draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { moveBy(it) },
                onDragStopped = { release(it) },
            ),
        ) {
            Box(
                Modifier.padding(top = 8.dp, bottom = 4.dp).width(32.dp).height(4.dp).align(Alignment.CenterHorizontally)
                    .background(GroveTheme.colors.hairlineStrong, RoundedCornerShape(50)),
            )
            SearchField(ui, act, focus)
        }
        val listState = rememberLazyListState()
        if (ui.query.isBlank()) {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().nestedScroll(connection),
                state = listState,
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                var last = ""
                ui.drawerApps.forEach { e ->
                    val sec = sectionOf(e.label)
                    if (sec != last) {
                        last = sec
                        item(key = "h:$sec") { Letter(sec) }
                    }
                    item(key = e.id) { DrawerName(e, ui, act) }
                }
            }
        } else {
            ui.answer?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
                )
            }
            // The best hit is selected: keep it in view as the query changes (audit F7).
            LaunchedEffect(ui.hits.firstOrNull()?.entry?.id) { listState.scrollToItem(0) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().nestedScroll(connection), state = listState, contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
                items(ui.hits.take(30), key = { it.entry.id }) { hit -> HitRow(hit, hit === ui.hits.first(), ui, act) }
            }
        }
    }
}

@Composable
private fun SearchField(ui: HomeUi, act: HomeActions, focus: FocusRequester) {
    BasicTextField(
        value = ui.query,
        onValueChange = act.onQuery,
        singleLine = true,
        textStyle = MossType.prompt.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(GroveTheme.colors.accent),
        // No suggestions, no learning: queries are commands, not prose (audit F20).
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Go,
            platformImeOptions = PlatformImeOptions("flagNoPersonalizedLearning"),
        ),
        keyboardActions = KeyboardActions(onGo = { if (ui.query.isNotBlank()) ui.hits.firstOrNull()?.let { act.onOpen(it.entry) } }),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .focusRequester(focus)
            .semantics { contentDescription = ui.searchHint },
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = Sizes.primary)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(Radius.control))
                    .border(2.dp, GroveTheme.colors.accent, RoundedCornerShape(Radius.control))
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (ui.query.isEmpty()) Text(ui.searchHint, style = MossType.prompt, color = MaterialTheme.colorScheme.onSurfaceVariant)
                inner()
            }
        },
    )
}

@Composable
private fun Letter(sec: String) {
    Text(
        sec,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, top = 12.dp, bottom = 2.dp).semantics { heading() },
    )
}

private val drawerName @Composable get() = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 24.sp)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerName(e: Entry, ui: HomeUi, act: HomeActions) {
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Text(
            e.label,
            style = drawerName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .heightIn(min = Sizes.touch)
                .combinedClickable(onLongClickLabel = "More actions", onClick = { act.onOpen(e) }, onLongClick = { menu = true })
                .padding(vertical = 12.dp),
        )
        PaperMenu(menu, { menu = false }, entryMenu(e, false, 0, 0, ui, act))
    }
}

/** A search hit: name, alias, kind; only that run is the target. The best hit is inverted (Go opens it). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HitRow(hit: Hit, selected: Boolean, ui: HomeUi, act: HomeActions) {
    var menu by remember { mutableStateOf(false) }
    val bg = if (selected) MaterialTheme.colorScheme.inverseSurface else androidx.compose.ui.graphics.Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface
    val sub = if (selected) fg else MaterialTheme.colorScheme.onSurfaceVariant
    val armed = ui.armed == hit.entry.id
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
        Row(
            Modifier
                .background(bg, RoundedCornerShape(Radius.control))
                .combinedClickable(onLongClickLabel = "More actions", onClick = { act.onOpen(hit.entry) }, onLongClick = { menu = true })
                .semantics { this.selected = selected }
                .heightIn(min = Sizes.touch)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val ink = if (selected) fg else GroveTheme.colors.accent
            Text(
                buildAnnotatedString {
                    if (armed) append("Go again: ")
                    val start = length
                    append(hit.entry.label)
                    hit.matched.forEach { r ->
                        if (r.last < hit.entry.label.length) addStyle(SpanStyle(color = ink, fontWeight = FontWeight.SemiBold), start + r.first, start + r.last + 1)
                    }
                },
                style = drawerName,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            hit.entry.alias?.takeIf { !it.startsWith("?") }?.let {
                Text(
                    it,
                    style = GroveTheme.mono.copy(fontSize = MaterialTheme.typography.bodySmall.fontSize),
                    color = sub,
                    modifier = Modifier
                        .border(1.dp, if (selected) fg else GroveTheme.colors.hairline, RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
            if (hit.entry.kind != Kind.APP) Text(kindLabel(hit.entry), style = MaterialTheme.typography.bodySmall, color = sub, maxLines = 1)
        }
        if (hit.entry.kind != Kind.HOST && hit.entry.kind != Kind.FILE && !hit.entry.id.startsWith("cmd:?")) {
            PaperMenu(menu, { menu = false }, entryMenu(hit.entry, false, 0, 0, ui, act))
        }
    }
}

/** The level while brightness changes: a thin rail on the end edge and a plate; gone when idle (12A). */
@Composable
private fun BrightnessRail(level: Float?, text: String) {
    var shown by remember { mutableStateOf(0f) }
    if (level != null) shown = level
    AnimatedVisibility(level != null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(homeInsets)) {
            Box(
                Modifier.align(Alignment.CenterEnd).padding(end = 6.dp).width(4.dp).fillMaxHeight(0.66f)
                    .background(GroveTheme.colors.hairline, RoundedCornerShape(50)),
            ) {
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(shown.coerceIn(0.02f, 1f))
                        .background(GroveTheme.colors.accent, RoundedCornerShape(50)),
                )
            }
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 160.dp)
                    .background(MaterialTheme.colorScheme.inverseSurface, RoundedCornerShape(Radius.control))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .semantics { paneTitle = "Brightness" },
            )
        }
    }
}

/** The paper snackbar (inverse plate, one underlined action) at the page's bottom. */
@Composable
fun SnackLine(s: Snack, onAction: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .background(MaterialTheme.colorScheme.inverseSurface, RoundedCornerShape(Radius.control))
            .semantics { paneTitle = "Message" }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            s.text,
            color = MaterialTheme.colorScheme.inverseOnSurface,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        s.action?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                style = MaterialTheme.typography.labelLarge.copy(textDecoration = TextDecoration.Underline),
                modifier = Modifier.clickable(onClick = onAction).padding(start = 16.dp),
            )
        }
    }
}
