package nixconf.moss.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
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
import androidx.compose.ui.unit.dp
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.Radius
import nixconf.core.ui.Sizes
import nixconf.moss.Snack
import nixconf.moss.model.Entry
import nixconf.moss.model.GestureFeedback
import nixconf.moss.model.Hint
import nixconf.moss.model.Hit
import nixconf.moss.model.Kind
import nixconf.moss.model.Pt
import nixconf.moss.model.Tone
import nixconf.moss.model.kindLabel
import nixconf.moss.model.showFavourites

/** Everything home draws; previews build it from fixtures. */
data class HomeUi(
    val clock: Pair<String, String>?,
    val hints: List<Hint>,
    val favourites: List<Entry>,
    val query: String,
    val searching: Boolean,
    val hits: List<Hit>,
    val plate: String?,
    val feedback: GestureFeedback = GestureFeedback.HIDDEN,
    val armed: String? = null,
    val snack: Snack? = null,
    val isHome: Boolean = true,
    val full: Boolean = false,
)

/** What home does when touched. */
data class HomeActions(
    val onQuery: (String) -> Unit = {},
    val onSearch: (Boolean) -> Unit = {},
    val onOpen: (Entry) -> Unit = {},
    val onHintTap: () -> Unit = {},
    val onHint: (Hint) -> Unit = {},
    val onClock: () -> Unit = {},
    val onSheet: () -> Unit = {},
    val onStroke: (List<Pt>, Float) -> Boolean = { _, _ -> false },
    val onLongPress: () -> Unit = {},
    val onDoubleTap: () -> Unit = {},
    val onPlateShown: () -> Unit = {},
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
)

/** Decision 1D + 2B (design/moss/moss.html): top band, gesture middle, favourites, type box. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(ui: HomeUi, act: HomeActions, modifier: Modifier = Modifier, backdrop: @Composable () -> Unit = {}) {
    val density = LocalDensity.current.density
    // Keyboard dismissed with nothing typed: leave search, so the middle takes gestures again (audit F2).
    // A popup (a long-press menu) takes window focus and hides the IME too: that's not a dismissal.
    val imeVisible = WindowInsets.isImeVisible
    val focused = LocalWindowInfo.current.isWindowFocused
    var imeWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible, focused) {
        if (imeWasVisible && !imeVisible && focused && ui.searching && ui.query.isBlank()) act.onSearch(false)
        if (focused) imeWasVisible = imeVisible
    }
    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        backdrop()
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            TopBand(ui, act, Modifier.pointerInput(Unit) {
                var pulled = 0f
                detectVerticalDragGestures(
                    onDragStart = { pulled = 0f },
                    onVerticalDrag = { _, dy -> pulled += dy },
                    onDragEnd = { if (pulled > 48 * density) act.onSheet() },
                )
            })
            if (!ui.isHome) NotHome(act.onBecomeHome)
            if (!showFavourites(ui.searching, ui.query)) {
                Results(ui, act, Modifier.weight(1f))
            } else if (ui.searching) {
                Spacer(Modifier.weight(1f))
                Favourites(ui, act, Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState(), reverseScrolling = true))
                Spacer(Modifier.height(8.dp))
            } else {
                GestureCanvas(
                    onStroke = { act.onStroke(it, density) },
                    onDoubleTap = act.onDoubleTap,
                    onLongPress = act.onLongPress,
                    plate = ui.plate,
                    onPlateShown = act.onPlateShown,
                    feedback = ui.feedback,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                Favourites(ui, act, Modifier.verticalSwipes(density, up = { act.onSearch(true) }, down = act.onSheet))
                Spacer(Modifier.height(24.dp))
            }
            ui.snack?.let { SnackLine(it, act.onSnackAction) }
            Prompt(ui, act, Modifier.verticalSwipes(density, up = { act.onSearch(true) }, down = act.onSheet))
        }
    }
}

/** Swipe up types, swipe down opens the devices: both from the thumb zone (audit F6). */
private fun Modifier.verticalSwipes(density: Float, up: () -> Unit, down: () -> Unit) = pointerInput(Unit) {
    var pulled = 0f
    detectVerticalDragGestures(
        onDragStart = { pulled = 0f },
        onVerticalDrag = { _, dy -> pulled += dy },
        onDragEnd = {
            when {
                pulled < -48 * density -> up()
                pulled > 48 * density -> down()
            }
        },
    )
}

@Composable
private fun NotHome(onFix: () -> Unit) {
    Text(
        "Moss isn't the home app · tap to fix",
        style = MossType.hint,
        color = GroveTheme.colors.warning,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onFix).padding(horizontal = 24.dp, vertical = 8.dp),
    )
}

private fun toneWord(t: Tone) = when (t) {
    Tone.MUTED -> "note"
    Tone.WARNING -> "warning"
    Tone.ERROR -> "problem"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopBand(ui: HomeUi, act: HomeActions, modifier: Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 12.dp)) {
        Column(Modifier.weight(1f)) {
            ui.clock?.let { (time, date) ->
                Column(Modifier.clickable(onClickLabel = "Alarms", onClick = act.onClock)) {
                    Text(time, style = MossType.clock)
                    Text(date, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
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

/** A long-press menu for an entry, the same on home and in results (decision 6C). */
@Composable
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Favourites(ui: HomeUi, act: HomeActions, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        if (ui.favourites.isEmpty()) {
            // First run: say what to do instead of a blank page (audit F12).
            Text("Type to find an app.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Long-press a result to keep it here.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                        .fillMaxWidth()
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Results(ui: HomeUi, act: HomeActions, modifier: Modifier) {
    val hits = ui.hits
    val state = rememberLazyListState()
    // The selected row is the best hit: keep it in view as the query changes (audit F7).
    LaunchedEffect(hits.firstOrNull()?.entry?.id) { state.scrollToItem(0) }
    // Best result nearest the thumb: the list is drawn bottom-up.
    LazyColumn(modifier.fillMaxWidth(), state = state, reverseLayout = true) {
        items(hits.take(30), key = { it.entry.id }) { hit ->
            val selected = hit === hits.first()
            var menu by remember { mutableStateOf(false) }
            val bg = if (selected) MaterialTheme.colorScheme.inverseSurface else androidx.compose.ui.graphics.Color.Transparent
            val fg = if (selected) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface
            val armed = ui.armed == hit.entry.id
            Box {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .background(bg, RoundedCornerShape(Radius.control))
                        .combinedClickable(onLongClickLabel = "More actions", onClick = { act.onOpen(hit.entry) }, onLongClick = { menu = true })
                        .semantics { this.selected = selected }
                        .heightIn(min = Sizes.rowMin)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                        style = MaterialTheme.typography.bodyLarge,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    hit.entry.alias?.takeIf { !it.startsWith("?") }?.let {
                        Text(
                            it,
                            style = GroveTheme.mono.copy(fontSize = MaterialTheme.typography.bodySmall.fontSize),
                            color = if (selected) fg else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .border(1.dp, if (selected) fg else GroveTheme.colors.hairline, RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                    Text(kindLabel(hit.entry), style = MaterialTheme.typography.bodySmall, color = if (selected) fg else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (hit.entry.kind != Kind.HOST && !hit.entry.id.startsWith("cmd:?")) {
                    PaperMenu(menu, { menu = false }, entryMenu(hit.entry, false, 0, 0, ui, act))
                }
            }
        }
    }
}

/** The paper snackbar (inverse plate, one underlined action), above the type box or the page's bottom. */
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

@Composable
private fun Prompt(ui: HomeUi, act: HomeActions, modifier: Modifier) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    LaunchedEffect(ui.searching) {
        if (ui.searching) {
            focus.requestFocus()
        } else {
            keyboard?.hide()
            focusManager.clearFocus()
        }
    }
    val ring = if (ui.searching) GroveTheme.colors.accent else GroveTheme.colors.hairline
    val width = if (ui.searching) 2.dp else 1.dp
    Box(modifier.fillMaxWidth().imePadding().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)) {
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
            keyboardActions = KeyboardActions(onGo = { ui.hits.firstOrNull()?.let { act.onOpen(it.entry) } }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus)
                .onFocusChanged { if (it.isFocused) act.onSearch(true) }
                .semantics { contentDescription = "Search apps, hosts and commands" },
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = Sizes.primary)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(Radius.control))
                        .border(width, ring, RoundedCornerShape(Radius.control))
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (ui.query.isEmpty()) {
                        Text("Type an app, host or command", style = MossType.prompt, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    inner()
                }
            },
        )
    }
}
