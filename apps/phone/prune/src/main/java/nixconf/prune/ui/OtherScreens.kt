package nixconf.prune.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import nixconf.core.R
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.InlineConfirm
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.SettingsRow
import nixconf.core.ui.Sizes
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.prune.Access
import nixconf.prune.Prune
import nixconf.prune.Store
import nixconf.prune.UiState
import nixconf.prune.model.Change
import nixconf.prune.model.ChannelState
import nixconf.prune.model.Importance

@Composable
private fun Body(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Command(text: String, onCopy: (String) -> Unit) {
    Column(Modifier.padding(top = Space.s)) {
        Text(
            text,
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(Radius.control))
                .border(Border.hairline, GroveTheme.colors.hairline, RoundedCornerShape(Radius.control))
                .padding(horizontal = Space.m, vertical = Space.s),
            style = GroveTheme.mono,
        )
        QuietButton("Copy command", onClick = { onCopy(text) })
    }
}

@Composable
private fun Step(number: Int, done: Boolean, title: String, content: @Composable ColumnScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        val ink = GroveTheme.colors.accent
        Box(
            Modifier.size(28.dp).then(
                if (done) Modifier.background(ink, CircleShape) else Modifier.border(Border.focus, MaterialTheme.colorScheme.outline, CircleShape),
            ),
            contentAlignment = Alignment.Center,
        ) {
            if (done) {
                Icon(painterResource(R.drawable.ic_check), contentDescription = "Done", tint = GroveTheme.colors.onAccent, modifier = Modifier.size(18.dp))
            } else {
                Text("$number", style = MaterialTheme.typography.labelLarge)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

/** Until Prune has both notification access and a companion link. */
@Composable
fun SetupScreen(
    ui: UiState,
    linkError: String?,
    onOpenAccess: () -> Unit,
    onCopy: (String) -> Unit,
    onLink: () -> Unit,
    onCheck: () -> Unit,
) {
    val context = LocalContext.current
    Screen(
        topBar = { TopBar("Set up Prune", large = true) },
        bottomBar = {
            Row(Modifier.fillMaxWidth().padding(Space.gutter), horizontalArrangement = Arrangement.End) {
                InkButton("Check again", onClick = onCheck)
            }
        },
    ) {
        Banner(
            "Prune needs two kinds of access before it can see and change other apps' notification categories. It never reads your notifications.",
            Tone.Info,
            Modifier.padding(horizontal = Space.gutter, vertical = Space.s),
        )
        Step(1, ui.listenerGranted, "Notification access") {
            if (ui.listenerGranted) {
                Body("Granted.")
            } else {
                Body("Turn on Prune in Android's notification access list. Or, from a computer:")
                Command(Access.allowListenerCommand(context), onCopy)
                PaperButton("Open notification access", onClick = onOpenAccess, modifier = Modifier.padding(top = Space.s))
            }
        }
        Step(2, ui.associations > 0, "Companion device link") {
            if (ui.associations > 0) {
                Body("Linked (${ui.associations}).")
            } else {
                Body(
                    "Android lets an app change other apps' categories only once it is linked to a companion device. " +
                        "The link names no real device and stays after a reboot. From a computer with ADB:",
                )
                Command(Access.associateCommand(context), onCopy)
                Body("Or link a Bluetooth device near you (your laptop or earbuds):", Modifier.padding(top = Space.s))
                PaperButton("Link a Bluetooth device", onClick = onLink, modifier = Modifier.padding(top = Space.s))
                if (linkError != null) Text(linkError, Modifier.padding(top = Space.s), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
        if (Access.isXiaomi) {
            Step(3, ui.connected, "Autostart (Xiaomi)") {
                if (ui.connected) {
                    Body("Connected.")
                } else {
                    Body("HyperOS only connects Prune's notification access once Prune may autostart. Turn on Autostart for Prune, or from a computer:")
                    Command(Access.autostartCommand(context), onCopy)
                    PaperButton("Open Autostart", onClick = { context.startActivity(Access.autostartSettings(context)) }, modifier = Modifier.padding(top = Space.s))
                }
            }
        }
    }
}

private fun ChannelState.label() = when {
    importance == Importance.NONE -> "Blocked"
    importance <= Importance.LOW -> if (vibrates) "Silent" else "Silent, no buzz"
    !vibrates -> "No buzz"
    else -> "Alerting"
}

/** Every channel Prune has changed, with Restore. */
@Composable
fun ChangesScreen(ui: UiState, onBack: () -> Unit) {
    var confirmAll by remember { mutableStateOf(false) }
    val changes = ui.log.changes
    Screen(
        scroll = false,
        topBar = {
            TopBar(
                "Changes",
                nav = NavIcon.Back,
                navLabel = "Back",
                onNav = onBack,
                subtitle = "${changes.size} ${if (changes.size == 1) "category" else "categories"} changed",
                trailing = { if (changes.isNotEmpty()) QuietButton("Restore all", onClick = { confirmAll = true }) },
            )
        },
        snackbarHost = { NoticeHost(ui) },
    ) {
        if (changes.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                StatusBlock(R.drawable.ic_history, "Nothing changed yet", body = "Categories you block, silence or un-buzz show up here, ready to restore.")
            }
            return@Screen
        }
        if (confirmAll) {
            InlineConfirm(
                "Restore all ${changes.size}?",
                Modifier.padding(Space.gutter),
                body = "Every category goes back to how its app had it before Prune.",
            ) {
                QuietButton("Cancel", onClick = { confirmAll = false })
                InkButton("Restore all", onClick = {
                    confirmAll = false
                    Prune.restore(changes)
                })
            }
        }
        val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
        LazyColumn(Modifier.weight(1f)) {
            items(changes, key = { it.key }) { c -> ChangeRow(c, fmt) }
        }
    }
}

@Composable
private fun ChangeRow(c: Change, fmt: DateFormat) {
    Row(Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.xs, top = Space.s, bottom = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(c.channelName, style = MaterialTheme.typography.bodyLarge)
            Text("${c.app} · ${c.after.label()} (was ${c.before.label().lowercase()})", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(fmt.format(Date(c.at)), style = MaterialTheme.typography.labelMedium, color = GroveTheme.colors.fgFaint)
        }
        QuietButton("Restore", onClick = { Prune.restore(listOf(c)) })
    }
    HorizontalDivider(Modifier.padding(start = Space.gutter), thickness = Border.hairline, color = GroveTheme.colors.hairlineSoft)
}

@Composable
private fun Field(label: String, initial: String, onDone: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.s)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        BasicTextField(
            value = value,
            onValueChange = {
                value = it
                onDone(it)
            },
            singleLine = true,
            textStyle = GroveTheme.mono.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(GroveTheme.colors.accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.padding(top = Space.xs).fillMaxWidth().height(Sizes.primary)
                .border(Border.hairline, GroveTheme.colors.hairlineStrong, RoundedCornerShape(Radius.control))
                .padding(horizontal = 14.dp, vertical = 17.dp),
        )
    }
}

@Composable
fun SettingsScreen(ui: UiState, onBack: () -> Unit, onCopy: (String) -> Unit) {
    val context = LocalContext.current
    Screen(topBar = { TopBar("Settings", nav = NavIcon.Back, navLabel = "Back", onNav = onBack) }) {
        Text(
            "Sorting with peacelily",
            Modifier.padding(start = Space.gutter, top = Space.sectionAbove, bottom = Space.sectionBelow),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Body("Sends app names, package names, category names and descriptions to this server on your tailnet. Never notification contents.", Modifier.padding(horizontal = Space.gutter))
        Field("Model server (OpenAI-compatible)", Prune.store.serverUrl) { Prune.store.serverUrl = it }
        Field("Model", Prune.store.model) { Prune.store.model = it }
        FlowRow(Modifier.padding(horizontal = Space.xs)) {
            QuietButton("Use defaults", onClick = {
                Prune.store.serverUrl = Store.DEFAULT_SERVER
                Prune.store.model = Store.DEFAULT_MODEL
                onBack()
            })
        }
        Text(
            "Access",
            Modifier.padding(start = Space.gutter, top = Space.sectionAbove, bottom = Space.sectionBelow),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SettingsRow("Notification access", icon = R.drawable.ic_notifications, supporting = if (ui.connected) "Granted, connected" else "Granted, not connected")
        SettingsRow("Companion link", icon = R.drawable.ic_smartphone, supporting = "${ui.associations} linked")
        Column(Modifier.padding(horizontal = Space.gutter)) {
            Body("To link again from a computer:", Modifier.padding(top = Space.s))
            Command(Access.associateCommand(context), onCopy)
        }
    }
}
