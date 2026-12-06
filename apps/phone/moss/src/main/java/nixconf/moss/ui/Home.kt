package nixconf.moss.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.Radius
import nixconf.core.ui.Sizes
import nixconf.moss.model.Entry
import nixconf.moss.model.Hint
import nixconf.moss.model.Hit
import nixconf.moss.model.Kind
import nixconf.moss.model.GestureFeedback
import nixconf.moss.model.Pt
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
)

/** What home does when touched. */
data class HomeActions(
    val onQuery: (String) -> Unit = {},
    val onSearch: (Boolean) -> Unit = {},
    val onOpen: (Entry) -> Unit = {},
    val onHint: (Hint) -> Unit = {},
    val onSheet: () -> Unit = {},
    val onStroke: (List<Pt>, Float) -> Boolean = { _, _ -> false },
    val onDoubleTap: () -> Unit = {},
    val onLongPress: () -> Unit = {},
    val onPlateShown: () -> Unit = {},
    val onFavourite: (String) -> Unit = {},
    val onMoveUp: (String) -> Unit = {},
    val onHide: (String) -> Unit = {},
    val isFavourite: (String) -> Boolean = { false },
)

/** Decision 1D + 2B (design/moss/moss.html): top band, gesture middle, favourites, type box. */
@Composable
fun HomeScreen(ui: HomeUi, act: HomeActions, modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    Box(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(Modifier.fillMaxSize()) {
            TopBand(ui, act, Modifier.pointerInput(Unit) {
                // A pull down that starts in the band opens the device sheet.
                var pulled = 0f
                detectVerticalDragGestures(
                    onDragStart = { pulled = 0f },
                    onVerticalDrag = { _, dy -> pulled += dy },
                    onDragEnd = { if (pulled > 48 * density) act.onSheet() },
                )
            })
            if (!showFavourites(ui.searching, ui.query)) {
                Results(ui.hits, act, Modifier.weight(1f))
            } else if (ui.searching) {
                Spacer(Modifier.weight(1f))
                Favourites(ui.favourites, act, Modifier)
                Spacer(Modifier.height(8.dp))
            } else {
                GestureCanvas(
                    onStroke = { act.onStroke(it, density) },
                    feedback = ui.feedback,
                    onDoubleTap = act.onDoubleTap,
                    onLongPress = act.onLongPress,
                    plate = ui.plate,
                    onPlateShown = act.onPlateShown,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                Favourites(ui.favourites, act, Modifier.swipeUp(density) { act.onSearch(true) })
                Spacer(Modifier.height(24.dp))
            }
            Prompt(ui, act, Modifier.swipeUp(density) { act.onSearch(true) })
        }
    }
}

private fun Modifier.swipeUp(density: Float, onUp: () -> Unit) = pointerInput(Unit) {
    var pulled = 0f
    detectVerticalDragGestures(
        onDragStart = { pulled = 0f },
        onVerticalDrag = { _, dy -> pulled += dy },
        onDragEnd = { if (pulled < -48 * density) onUp() },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopBand(ui: HomeUi, act: HomeActions, modifier: Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 16.dp)) {
        Column(Modifier.weight(1f)) {
            ui.clock?.let { (time, date) ->
                Text(time, style = MossType.clock)
                Text(date, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ui.hints.forEach { h ->
                val color = toneColor(h.tone)
                Text(
                    buildAnnotatedString {
                        h.strong?.let { withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(it) } }
                        append(h.text)
                    },
                    style = MossType.hint,
                    color = color,
                    modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { act.onHint(h) }),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Favourites(list: List<Entry>, act: HomeActions, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        list.forEach { e ->
            var menu by remember { mutableStateOf(false) }
            Box {
                Text(
                    e.label,
                    style = MossType.favourite,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = Sizes.touch)
                        .combinedClickable(onClick = { act.onOpen(e) }, onLongClick = { menu = true })
                        .padding(vertical = 10.dp),
                )
                PaperMenu(menu, { menu = false }, listOf("Move up" to { act.onMoveUp(e.id) }, "Remove from home" to { act.onFavourite(e.id) }))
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

private fun kindWord(k: Kind) = when (k) {
    Kind.APP -> "app"
    Kind.COMMAND -> "command"
    Kind.HOST -> "device"
    Kind.SHORTCUT -> "shortcut"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Results(hits: List<Hit>, act: HomeActions, modifier: Modifier) {
    // Best result nearest the thumb: the list is drawn bottom-up.
    LazyColumn(modifier.fillMaxWidth(), reverseLayout = true) {
        items(hits.take(30), key = { it.entry.id }) { hit ->
            val selected = hit === hits.first()
            var menu by remember { mutableStateOf(false) }
            val bg = if (selected) MaterialTheme.colorScheme.inverseSurface else MaterialTheme.colorScheme.surface
            val fg = if (selected) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface
            Box {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .background(bg, RoundedCornerShape(Radius.control))
                        .combinedClickable(onClick = { act.onOpen(hit.entry) }, onLongClick = { menu = true })
                        .heightIn(min = Sizes.rowMin)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val ink = if (selected) fg else GroveTheme.colors.accent
                    Text(
                        buildAnnotatedString {
                            append(hit.entry.label)
                            hit.matched.forEach { r ->
                                if (r.last < hit.entry.label.length) addStyle(SpanStyle(color = ink, fontWeight = FontWeight.SemiBold), r.first, r.last + 1)
                            }
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = fg,
                        modifier = Modifier.weight(1f),
                    )
                    hit.entry.alias?.let {
                        Text(
                            it,
                            style = GroveTheme.mono.copy(fontSize = MaterialTheme.typography.bodySmall.fontSize),
                            color = if (selected) fg else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .border(1.dp, if (selected) fg else GroveTheme.colors.hairline, RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                    Text(kindWord(hit.entry.kind), style = MaterialTheme.typography.bodySmall, color = if (selected) fg else GroveTheme.colors.fgFaint)
                }
                val items = buildList {
                    add((if (act.isFavourite(hit.entry.id)) "Remove from home" else "Add to home") to { act.onFavourite(hit.entry.id) })
                    if (hit.entry.kind == Kind.APP) add("Hide" to { act.onHide(hit.entry.id) })
                }
                PaperMenu(menu, { menu = false }, items)
            }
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
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { ui.hits.firstOrNull()?.let { act.onOpen(it.entry) } }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus)
                .onFocusChanged { if (it.isFocused) act.onSearch(true) },
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(Sizes.primary)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(Radius.control))
                        .border(width, ring, RoundedCornerShape(Radius.control))
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (ui.query.isEmpty()) {
                        Text("Type an app, host or command", style = MossType.prompt, color = GroveTheme.colors.fgFaint)
                    }
                    inner()
                }
            },
        )
    }
}
