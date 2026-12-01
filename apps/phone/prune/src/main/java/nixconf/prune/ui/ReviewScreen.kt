package nixconf.prune.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import nixconf.core.R
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.MenuItem
import nixconf.core.ui.PaperButton
import nixconf.core.ui.PaperSnackbar
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.core.ui.TopBarAction
import nixconf.prune.Access
import nixconf.prune.AiStatus
import nixconf.prune.Prune
import nixconf.prune.UiState
import nixconf.prune.model.Action
import nixconf.prune.model.ChannelInfo
import nixconf.prune.model.ChannelState
import nixconf.prune.model.Importance
import nixconf.prune.model.Verdict

/** One row of the review list. */
private sealed interface Row {
    val key: String

    data class Section(val verdict: Verdict, val count: Int, val keys: List<String>) : Row {
        override val key get() = "section/$verdict"
    }

    data class App(val verdict: Verdict, val pkg: String, val label: String) : Row {
        override val key get() = "app/$verdict/$pkg"
    }

    data class Channel(val info: ChannelInfo) : Row {
        override val key get() = "ch/${info.key}"
    }
}

private fun Verdict.title() = when (this) {
    Verdict.Promo -> "Look like promos"
    Verdict.Unsure -> "Not sure"
    Verdict.Useful -> "Look useful"
}

private fun rows(ui: UiState, usefulOpen: Boolean): List<Row> {
    val channels = ui.channels.orEmpty()
    val out = mutableListOf<Row>()
    for (v in Verdict.entries) {
        val inV = channels.filter { ui.verdict(it.key) == v }
        if (inV.isEmpty()) continue
        out += Row.Section(v, inV.size, inV.filterNot { it.state.blocked }.map { it.key })
        if (v == Verdict.Useful && !usefulOpen) continue
        for ((pkg, list) in inV.groupBy { it.pkg }.entries.sortedBy { it.value.first().app.lowercase() }) {
            out += Row.App(v, pkg, list.first().app)
            list.sortedBy { it.name.lowercase() }.forEach { out += Row.Channel(it) }
        }
    }
    return out
}

@Composable
fun ReviewScreen(ui: UiState, onChanges: () -> Unit, onSettings: () -> Unit, onOpenApp: (String) -> Unit) {
    var usefulOpen by rememberSaveable { mutableStateOf(false) }
    val channels = ui.channels
    val apps = channels?.map { it.pkg }?.distinct()?.size ?: 0
    Screen(
        scroll = false,
        topBar = {
            TopBar(
                title = "Prune",
                large = true,
                subtitle = channels?.let { "$apps apps · ${it.size} categories" },
                actions = listOf(
                    TopBarAction(R.drawable.ic_refresh, "Scan again", onClick = { Prune.scan(announce = true) }),
                    TopBarAction(R.drawable.ic_history, "Changes (${ui.log.changes.size})", onClick = onChanges),
                ),
                overflow = listOf(
                    MenuItem("Sort with peacelily", onClick = { Prune.sortWithAi() }),
                    MenuItem("Settings", R.drawable.ic_tune, onClick = onSettings),
                ),
                overflowLabel = "More",
            )
        },
        bottomBar = { if (ui.selected.isNotEmpty()) ActionBar(ui) },
        snackbarHost = { NoticeHost(ui) },
    ) {
        when {
            ui.scanning != null && channels == null -> Scanning(ui)
            ui.scanError != null && channels == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                StatusBlock(R.drawable.ic_warning, "Couldn't read the categories", body = ui.scanError) {
                    InkButton("Try again", onClick = { Prune.scan() })
                }
            }
            channels == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val context = LocalContext.current
                StatusBlock(
                    R.drawable.ic_notifications,
                    "Waiting for notification access",
                    body = if (Access.isXiaomi) {
                        "Android hasn't connected Prune yet. On Xiaomi this needs Autostart: ${Access.autostartCommand(context)}"
                    } else {
                        "Android hasn't connected Prune's listener yet."
                    },
                ) {
                    InkButton("Connect again", onClick = { Prune.refreshAccess(); Prune.scan() })
                    if (Access.isXiaomi) PaperButton("Open Autostart", onClick = { context.startActivity(Access.autostartSettings(context)) })
                }
            }
            channels.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                StatusBlock(R.drawable.ic_notifications_off, "No categories found", body = "No app has told Android about its notification categories.")
            }
            else -> {
                if (ui.scanning != null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = GroveTheme.colors.accent)
                val list = rows(ui, usefulOpen)
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    if (ui.fixtures) {
                        item(key = "fixtures") {
                            Banner(
                                "Made-up apps for testing (debug build), not your phone's. Scan again to see yours.",
                                Tone.Warning,
                                Modifier.padding(horizontal = Space.gutter, vertical = Space.s),
                                action = "Scan again",
                                onAction = { Prune.scan(announce = true) },
                            )
                        }
                    }
                    item(key = "banner") { AiBanner(ui.aiStatus, ui.ai.isNotEmpty()) }
                    items(list, key = { it.key }) { row ->
                        when (row) {
                            is Row.Section -> SectionHeader(row, ui, usefulOpen) { usefulOpen = !usefulOpen }
                            is Row.App -> AppHeader(row.label) { onOpenApp(row.pkg) }
                            is Row.Channel -> ChannelRow(row.info, row.info.key in ui.selected) { Prune.toggle(row.info.key) }
                        }
                    }
                    item(key = "end") { Box(Modifier.padding(bottom = Space.xxxl)) }
                }
            }
        }
    }
}

@Composable
private fun Scanning(ui: UiState) {
    val s = ui.scanning ?: return
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(horizontal = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text("Reading categories", style = MaterialTheme.typography.titleLarge)
            if (s.total > 0) {
                LinearProgressIndicator(
                    progress = { s.done.toFloat() / s.total },
                    modifier = Modifier.fillMaxWidth().padding(vertical = Space.s),
                    color = GroveTheme.colors.accent,
                    trackColor = MaterialTheme.colorScheme.surfaceContainer,
                )
                Text("${s.app} · ${s.done} of ${s.total} apps", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun AiBanner(status: AiStatus, hasAi: Boolean) {
    val m = Modifier.padding(horizontal = Space.gutter, vertical = Space.s)
    when (status) {
        is AiStatus.Running -> Banner(
            "Sorting with peacelily… batch ${status.done + 1} of ${maxOf(status.total, 1)}. Only app and category names are sent.",
            Tone.Info,
            m,
        )
        is AiStatus.Failed -> Banner(
            "Couldn't reach peacelily (${status.message}), so these are sorted by keywords on the phone.",
            Tone.Warning,
            m,
            action = "Try again",
            onAction = { Prune.sortWithAi() },
        )
        else -> if (hasAi) {
            Banner("Sorted by peacelily from app and category names only. Notifications never leave the phone.", Tone.Info, m)
        } else {
            Banner(
                "Sorted by keywords on the phone. peacelily can sort better: it gets only app and category names.",
                Tone.Info,
                m,
                action = "Sort with peacelily",
                onAction = { Prune.sortWithAi() },
            )
        }
    }
}

@Composable
private fun SectionHeader(row: Row.Section, ui: UiState, usefulOpen: Boolean, onToggleUseful: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.xs, top = Space.sectionAbove, bottom = Space.sectionBelow),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${row.verdict.title()} · ${row.count}",
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            row.verdict == Verdict.Useful -> QuietButton(if (usefulOpen) "Hide" else "Show", onClick = onToggleUseful)
            row.keys.isNotEmpty() -> {
                val all = row.keys.all { it in ui.selected }
                QuietButton(if (all) "Clear" else "Select all", onClick = { Prune.select(row.keys, !all) }, ink = !all)
            }
        }
    }
}

@Composable
private fun AppHeader(label: String, onOpen: () -> Unit) {
    Column {
        HorizontalDivider(Modifier.padding(start = Space.gutter), thickness = Border.hairline, color = GroveTheme.colors.hairlineSoft)
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = "Open $label's notification settings", onClick = onOpen)
                .padding(start = Space.gutter, end = Space.gutter, top = Space.m, bottom = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = GroveTheme.colors.fgFaint, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun ChannelRow(c: ChannelInfo, selected: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .clickable(role = Role.Checkbox, onClick = onToggle)
            .padding(start = Space.xs, end = Space.gutter, top = Space.xxs, bottom = Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = selected,
            onCheckedChange = null,
            modifier = Modifier.padding(horizontal = Space.m),
            colors = CheckboxDefaults.colors(
                checkedColor = GroveTheme.colors.accent,
                checkmarkColor = GroveTheme.colors.onAccent,
                uncheckedColor = MaterialTheme.colorScheme.outline,
            ),
        )
        Column(Modifier.weight(1f).padding(vertical = Space.xs)) {
            Text(
                c.name,
                Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodyLarge,
                textDecoration = if (c.state.blocked) TextDecoration.LineThrough else null,
                color = if (c.state.blocked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            val sub = listOfNotNull(c.description.ifBlank { null }, c.group.ifBlank { null }).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        StatePill(c.state)
    }
}

/** The channel's current state when it isn't plain "alerting": Blocked, Silent, No buzz. */
@Composable
private fun StatePill(s: ChannelState) {
    val (text, color) = when {
        s.blocked -> "Blocked" to MaterialTheme.colorScheme.error
        s.silent -> "Silent" to GroveTheme.colors.info
        s.importance >= Importance.DEFAULT && !s.vibrates -> "No buzz" to MaterialTheme.colorScheme.onSurfaceVariant
        else -> return
    }
    Text(
        text,
        Modifier.padding(start = Space.s).border(Border.hairline, color, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
        style = MaterialTheme.typography.labelSmall,
        color = color,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
private fun ActionBar(ui: UiState) {
    Column {
        HorizontalDivider(thickness = Border.hairline, color = GroveTheme.colors.hairline)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${ui.selected.size} picked", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            PaperButton("Silent", onClick = { Prune.apply(Action.Silent) }, enabled = !ui.applying)
            PaperButton("No buzz", onClick = { Prune.apply(Action.NoBuzz) }, enabled = !ui.applying)
            InkButton("Block", onClick = { Prune.apply(Action.Block) }, enabled = !ui.applying)
        }
    }
}

@Composable
fun NoticeHost(ui: UiState) {
    val notice = ui.notice ?: return
    LaunchedEffect(notice.id) {
        delay(if (notice.undo != null) 8_000 else 4_000)
        Prune.dismissNotice()
    }
    PaperSnackbar(
        notice.text,
        Modifier.padding(Space.gutter),
        action = if (notice.undo != null) "Undo" else null,
        onAction = {
            notice.undo?.let { Prune.undo(it) }
            Prune.dismissNotice()
        },
    )
}
