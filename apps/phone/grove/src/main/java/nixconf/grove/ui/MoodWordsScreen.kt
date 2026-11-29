package nixconf.grove.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import nixconf.core.ui.Border
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.NavIcon
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.Sizes
import nixconf.core.ui.Space
import nixconf.core.ui.TopBar
import nixconf.grove.GroveServices
import nixconf.grove.MoodWordList
import nixconf.grove.R
import nixconf.core.R as CoreR

/**
 * Mood words (§7, D3; mockup "Mood words"): the words the wrap-up offers, in order. Each row
 * has a drag handle (drag it to move the word; TalkBack gets Move up / Move down
 * actions instead), the word in its own direction, and × to remove it; an add field with Add
 * at the end. Every change is saved at once ([nixconf.grove.MoodWords]).
 */
@Composable
internal fun MoodWordsScreen(app: GroveServices, onBack: () -> Unit) {
    val words by app.moodWords.words.collectAsState()
    var draft by rememberSaveable { mutableStateOf("") }
    var duplicate by rememberSaveable { mutableStateOf(false) }

    fun add() {
        val cleaned = MoodWordList.clean(draft) ?: return
        if (cleaned in words) {
            duplicate = true
            return
        }
        if (app.moodWords.add(draft) != null) draft = ""
    }

    Screen(topBar = { TopBar(stringResource(R.string.diary_mood_words), nav = NavIcon.Back, navLabel = stringResource(R.string.diary_back), onNav = onBack) }) {
        Text(
            stringResource(R.string.diary_mood_words_hint),
            Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, bottom = Space.s),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (words.isEmpty()) {
            Text(
                stringResource(R.string.diary_mood_words_empty),
                Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.m),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        WordList(words, onMove = app.moodWords::move, onRemove = app.moodWords::remove)
        AddWordRow(
            draft,
            onDraft = {
                draft = it
                duplicate = false
            },
            canAdd = MoodWordList.clean(draft) != null,
            onAdd = ::add,
            Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.s),
        )
        if (duplicate) {
            Text(
                stringResource(R.string.diary_mood_words_duplicate),
                Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.xs),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The rows, in a plain Column (a short list, inside the screen's scroll). A press on a row's
 * handle strip that moves past touch slop drags that row; anywhere else the press is left
 * alone (the screen scrolls, × removes). The gesture is read on the Column, which doesn't
 * move, not on the row under the finger, whose translation would feed back into its own
 * deltas. While dragging, the list shows a local [order] that swaps as the row passes half a
 * neighbour ([DragReorder]); letting go commits one [onMove] from where it started to where
 * it is.
 */
@Composable
private fun WordList(words: List<String>, onMove: (Int, Int) -> Unit, onRemove: (String) -> Unit) {
    var order by remember { mutableStateOf(words) }
    var dragged by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableStateMapOf<String, Float>() }
    // The gesture outlives a recomposition; it reads the list as it is now.
    val current by rememberUpdatedState(words)
    val move by rememberUpdatedState(onMove)
    LaunchedEffect(words) { if (dragged == null) order = words }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    /** The word whose row spans [y] (px from the Column's top), by the rows' measured heights. */
    fun wordAt(y: Float): String? {
        var top = 0f
        for (w in order) {
            val h = heights[w] ?: return null
            if (y < top + h) return w
            top += h
        }
        return null
    }

    fun dragBy(word: String, dy: Float) {
        offset += dy
        while (true) {
            val i = order.indexOf(word)
            val step = DragReorder.step(
                i,
                offset,
                sizeBefore = order.getOrNull(i - 1)?.let { heights[it] },
                sizeAfter = order.getOrNull(i + 1)?.let { heights[it] },
            )
            if (step.index == i) break
            order = MoodWordList.move(order, i, step.index)
            offset = step.offset
        }
    }

    val moveUp = stringResource(R.string.diary_move_up)
    val moveDown = stringResource(R.string.diary_move_down)
    Column(
        Modifier.fillMaxWidth().pointerInput(rtl) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val strip = (Space.xs + Sizes.touch).toPx()
                val onHandle = if (rtl) down.position.x >= size.width - strip else down.position.x <= strip
                if (!onHandle) return@awaitEachGesture
                val word = wordAt(down.position.y) ?: return@awaitEachGesture
                val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                    ?: return@awaitEachGesture
                order = current
                val from = order.indexOf(word)
                offset = 0f
                dragged = word
                dragBy(word, start.position.y - down.position.y)
                val completed = verticalDrag(start.id) { change ->
                    dragBy(word, change.positionChange().y)
                    change.consume()
                }
                val to = order.indexOf(word)
                dragged = null
                offset = 0f
                if (completed && from >= 0 && to >= 0 && to != from) move(from, to) else order = current
            }
        },
    ) {
        order.forEachIndexed { index, word ->
            key(word) {
                val lifted = dragged == word
                WordRow(
                    word,
                    onRemove = { onRemove(word) },
                    modifier = Modifier
                        .onSizeChanged { heights[word] = it.height.toFloat() }
                        .zIndex(if (lifted) 1f else 0f)
                        .graphicsLayer { translationY = if (lifted) offset else 0f }
                        .then(if (lifted) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier)
                        .semantics {
                            customActions = buildList {
                                if (index > 0) add(CustomAccessibilityAction(moveUp) { onMove(index, index - 1); true })
                                if (index < order.lastIndex) add(CustomAccessibilityAction(moveDown) { onMove(index, index + 1); true })
                            }
                        },
                )
            }
        }
    }
}

/** One word: drag handle (fgFaint, a 48 dp target), the word in `body`, × in fgMuted. */
@Composable
private fun WordRow(word: String, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = Space.xs, end = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Sizes.touch), contentAlignment = Alignment.Center) {
            Icon(painterResource(CoreR.drawable.ic_drag_indicator), contentDescription = null, tint = GroveTheme.colors.fgFaint, modifier = Modifier.size(20.dp))
        }
        Text(word, Modifier.weight(1f).padding(horizontal = Space.xs), style = MaterialTheme.typography.bodyLarge)
        IconButton(onClick = onRemove) {
            Icon(
                painterResource(CoreR.drawable.ic_close),
                contentDescription = stringResource(R.string.diary_mood_word_remove, word),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** The add field (48 high, radius 8; hairline, the ink ring when focused, ink caret) and Add (ink). */
@Composable
private fun AddWordRow(draft: String, onDraft: (String) -> Unit, canAdd: Boolean, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val label = stringResource(R.string.diary_mood_new_word)
    val shape = RoundedCornerShape(Radius.control)
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .weight(1f)
                .height(Sizes.touch)
                .border(
                    if (focused) Border.focus else Border.hairline,
                    if (focused) GroveTheme.colors.accent else GroveTheme.colors.hairlineStrong,
                    shape,
                )
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (draft.isEmpty()) Text(label, style = MaterialTheme.typography.bodyLarge, color = GroveTheme.colors.fgFaint)
            BasicTextField(
                value = draft,
                onValueChange = onDraft,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(GroveTheme.colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onAdd() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = label },
            )
        }
        InkButton(stringResource(R.string.diary_mood_add_word), onClick = onAdd, enabled = canAdd)
    }
}
