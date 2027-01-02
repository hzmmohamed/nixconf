package nixconf.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nixconf.core.R

/**
 * A whole screen on paper (§5 `Screen`): the surface behind the system bars, content inside
 * the safe-drawing insets (status and navigation bars, cutouts and the IME, so a field stays
 * above the keyboard), [topBar] above, an optional [bottomBar] below, and [snackbarHost]
 * floating at the bottom of the content, just above the bottom bar. The content scrolls
 * vertically unless [scroll] is false: a screen whose body is a lazy list passes false and
 * gives the list `Modifier.weight(1f)`.
 */
@Composable
fun Screen(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            topBar()
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val body = if (scroll) Modifier.fillMaxSize().verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()
                Column(body, content = content)
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) { snackbarHost() }
            }
            bottomBar()
        }
    }
}

/** The top bar's navigation icon; both auto-mirror (back points right in RTL). */
enum class NavIcon(val icon: Int) {
    Back(R.drawable.ic_arrow_back),
    Close(R.drawable.ic_close),
}

/**
 * One top-bar action: an icon button with [label] as its content description. [dot] adds the
 * 8 dp `warning` dot (the sync glyph when entries wait); say why in [label] too, since the dot
 * itself is not announced. [enabled] false greys it out (the Review's next week, on this week).
 */
@Immutable
data class TopBarAction(val icon: Int, val label: String, val dot: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit)

/** One overflow menu item. */
@Immutable
data class MenuItem(val label: String, val icon: Int? = null, val destructive: Boolean = false, val onClick: () -> Unit)

/**
 * The top bar (§5 `TopBar`): 64 high, an optional [nav] icon (described by [navLabel]), a
 * start-aligned [title] (`title`, or `headline` when [large], as on Home) with an optional
 * caption [subtitle], at most three [actions] (more are ignored: put them in [overflow]), an
 * overflow menu when [overflow] is not empty ([overflowLabel] describes its button), and
 * [trailing] at the end for a text action (Write's Save). [titleGuess] dashes a guessed date
 * in the title (a paper entry's "Written ~Spring 2019", see [GuessText]), [subtitleGuess] one in the
 * caption (a photo of that entry). The menu is paper: low surface,
 * strong hairline, radius 12, no shadow.
 */
@Composable
fun TopBar(
    title: String,
    modifier: Modifier = Modifier,
    nav: NavIcon? = null,
    navLabel: String = "",
    onNav: () -> Unit = {},
    subtitle: String? = null,
    large: Boolean = false,
    actions: List<TopBarAction> = emptyList(),
    overflow: List<MenuItem> = emptyList(),
    overflowLabel: String = "",
    trailing: @Composable RowScope.() -> Unit = {},
    titleGuess: IntRange? = null,
    subtitleGuess: IntRange? = null,
) {
    Row(
        modifier.fillMaxWidth().height(Sizes.topBar).padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (nav != null) {
            Tooltip(navLabel) { IconButton(onClick = onNav) { Icon(painterResource(nav.icon), contentDescription = navLabel) } }
        }
        Column(Modifier.weight(1f).padding(horizontal = Space.m).semantics { heading() }) {
            GuessText(
                title,
                titleGuess,
                style = if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                GuessText(
                    subtitle,
                    subtitleGuess,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        for (action in actions.take(3)) {
            Tooltip(action.label) {
                IconButton(onClick = action.onClick, enabled = action.enabled) {
                    Box {
                        Icon(painterResource(action.icon), contentDescription = action.label)
                        if (action.dot) WarningDot(Modifier.align(Alignment.TopEnd).offset(x = 1.dp))
                    }
                }
            }
        }
        if (overflow.isNotEmpty()) OverflowMenu(overflow, overflowLabel)
        trailing()
    }
}

/**
 * A long-press tooltip naming an icon-only button (§5 `TopBar`): the inversion plate, as
 * the snackbar. Nothing when [label] is empty.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Tooltip(label: String, content: @Composable () -> Unit) {
    if (label.isEmpty()) {
        content()
        return
    }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = {
            PlainTooltip(
                containerColor = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            ) { Text(label, style = MaterialTheme.typography.labelLarge) }
        },
        state = rememberTooltipState(),
        content = content,
    )
}

/** The 8 dp `warning` dot with a 2 dp surface ring, so it reads over the icon's stroke. */
@Composable
private fun WarningDot(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(Space.s + Space.xs)
            .border(Space.xxs, MaterialTheme.colorScheme.surface, CircleShape)
            .padding(Space.xxs)
            .background(GroveTheme.colors.warning, CircleShape),
    )
}

@Composable
private fun OverflowMenu(items: List<MenuItem>, label: String) {
    var open by remember { mutableStateOf(false) }
    Box {
        Tooltip(label) { IconButton(onClick = { open = true }) { Icon(painterResource(R.drawable.ic_more_vert), contentDescription = label) } }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(Radius.panel),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(Border.hairline, GroveTheme.colors.hairlineStrong),
        ) {
            for (item in items) {
                val color = if (item.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                DropdownMenuItem(
                    text = { Text(item.label, style = MaterialTheme.typography.bodyLarge, color = color) },
                    leadingIcon = item.icon?.let { { Icon(painterResource(it), contentDescription = null, tint = color) } },
                    onClick = {
                        open = false
                        item.onClick()
                    },
                )
            }
        }
    }
}
