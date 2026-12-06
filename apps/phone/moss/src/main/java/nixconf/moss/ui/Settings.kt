package nixconf.moss.ui

import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.NavIcon
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.SettingsRow
import nixconf.core.ui.SettingsTrailing
import nixconf.core.ui.TopBar
import nixconf.moss.HomeModel
import nixconf.moss.LockService
import nixconf.moss.Page
import nixconf.moss.launch.TERMUX_PERMISSION
import nixconf.moss.model.Binding
import nixconf.moss.model.Pt
import nixconf.moss.model.normalise
import nixconf.moss.model.rank

@Composable
private fun Section(title: String) = Text(
    title,
    style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp),
)

/** Settings: setup checklist, gestures, day clock, Syncthing key, hidden apps. */
@Composable
fun SettingsScreen(m: HomeModel) {
    val context = LocalContext.current
    BackHandler { m.page = Page.Home }
    var tick by remember { mutableStateOf(0) } // re-read prefs after an edit
    Screen(topBar = { TopBar("Moss", nav = NavIcon.Back, navLabel = "Back", onNav = { m.page = Page.Home }) }) {
        tick.let {}
        Section("Setup")
        SettingsRow("Home app", supporting = "Choose Moss as the default home app", trailing = SettingsTrailing.Chevron) {
            m.openSystem(Settings.ACTION_HOME_SETTINGS)
        }
        val termux = context.checkSelfPermission(TERMUX_PERMISSION) == PackageManager.PERMISSION_GRANTED
        SettingsRow(
            "Run commands in Termux",
            supporting = if (termux) "Allowed. Termux also needs allow-external-apps = true" else "Not allowed: Permissions → Run commands in Termux",
            supportingColor = if (termux) androidx.compose.ui.graphics.Color.Unspecified else GroveTheme.colors.warning,
            trailing = SettingsTrailing.Chevron,
        ) { m.openAppDetails() }
        SettingsRow(
            "Lock on double tap",
            supporting = if (LockService.enabled) "On" else "Off: Accessibility → Moss: lock on double tap",
            trailing = SettingsTrailing.Chevron,
        ) { m.openSystem(Settings.ACTION_ACCESSIBILITY_SETTINGS) }

        Section("Gestures")
        SettingsRow("Gestures", supporting = "${m.bindings.size} drawn shapes", trailing = SettingsTrailing.Chevron) { m.page = Page.Gestures }

        Section("Day clock")
        val clock = m.prefs.clock
        fun pick(t: LocalTime, set: (LocalTime) -> Unit) =
            TimePickerDialog(context, { _, h, min -> set(LocalTime.of(h, min)); tick++; m.updateClock() }, t.hour, t.minute, true).show()
        SettingsRow("From", trailing = SettingsTrailing.Value(clock.from.toString())) { pick(clock.from) { m.prefs.clock = m.prefs.clock.copy(from = it) } }
        SettingsRow("Until", trailing = SettingsTrailing.Value(clock.to.toString())) { pick(clock.to) { m.prefs.clock = m.prefs.clock.copy(to = it) } }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DayOfWeek.entries.forEach { d ->
                val on = d in clock.days
                Text(
                    d.getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                    color = if (on) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .size(40.dp)
                        .background(if (on) MaterialTheme.colorScheme.inverseSurface else MaterialTheme.colorScheme.surface, RoundedCornerShape(Radius.control))
                        .border(1.dp, GroveTheme.colors.hairline, RoundedCornerShape(Radius.control))
                        .clickable {
                            m.prefs.clock = clock.copy(days = if (on) clock.days - d else clock.days + d)
                            tick++
                            m.updateClock()
                        }
                        .padding(top = 10.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }

        Section("Syncthing")
        var key by remember { mutableStateOf(m.prefs.syncthingKey) }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("API key (Syncthing-Fork → Settings → API key), for the \"sync behind\" hint", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BasicTextField(
                key,
                { key = it; m.prefs.syncthingKey = it },
                singleLine = true,
                textStyle = GroveTheme.mono.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(GroveTheme.colors.accent),
                modifier = Modifier
                    .padding(vertical = 8.dp)
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(Radius.control))
                    .border(1.dp, GroveTheme.colors.hairline, RoundedCornerShape(Radius.control))
                    .padding(12.dp),
            )
        }

        val hidden = m.prefs.hidden
        if (hidden.isNotEmpty()) {
            Section("Hidden apps")
            hidden.sorted().forEach { id ->
                SettingsRow(m.entryFor(id)?.label ?: id, supporting = "Tap to show it in search again") { m.unhide(id); tick++ }
            }
        }
    }
}

/** A gesture's first sample, small, in ink. */
@Composable
private fun Shape(samples: List<List<Pt>>) {
    val ink = GroveTheme.colors.accent
    Canvas(Modifier.size(32.dp)) {
        val pts = samples.firstOrNull()?.let(::normalise) ?: return@Canvas
        val s = size.minDimension * 0.8f
        val c = Offset(size.width / 2, size.height / 2)
        val path = Path().apply {
            moveTo(c.x + pts[0].x * s, c.y + pts[0].y * s)
            pts.drop(1).forEach { lineTo(c.x + it.x * s, c.y + it.y * s) }
        }
        drawPath(path, ink, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
fun GesturesScreen(m: HomeModel) {
    BackHandler { m.page = Page.Settings }
    Screen(topBar = { TopBar("Gestures", nav = NavIcon.Back, navLabel = "Back", onNav = { m.page = Page.Settings }) }) {
        Text(
            "Draw in the middle of home. Long-press a gesture to remove it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        m.bindings.forEach { b ->
            var menu by remember { mutableStateOf(false) }
            Box {
                val target = m.entryFor(b.targetId)
                SettingsRow(
                    target?.label ?: "Missing app",
                    supporting = if (target == null) "Its app was uninstalled; this gesture does nothing" else null,
                    supportingColor = GroveTheme.colors.warning,
                    trailing = SettingsTrailing.Custom { Shape(b.samples) },
                ) { menu = true }
                PaperMenu(menu, { menu = false }, listOf("Remove" to { m.removeBinding(b.gestureName) }))
            }
        }
        SettingsRow("Draw a new gesture", trailing = SettingsTrailing.Chevron) { m.page = Page.Record }
    }
}

/** Record a gesture: draw it twice, then choose what it opens from the same search. */
@Composable
fun RecordScreen(m: HomeModel) {
    BackHandler { m.page = Page.Gestures }
    val samples = remember { mutableStateListOf<List<Pt>>() }
    var query by remember { mutableStateOf("") }
    Screen(scroll = false, topBar = { TopBar("New gesture", nav = NavIcon.Back, navLabel = "Back", onNav = { m.page = Page.Gestures }) }) {
        if (samples.size < 2) {
            Text(
                if (samples.isEmpty()) "Draw the shape below." else "Once more, the same way.",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(16.dp),
            )
            GestureCanvas(
                onStroke = { samples.add(it) },
                onDoubleTap = {},
                onLongPress = {},
                plate = null,
                onPlateShown = {},
                modifier = Modifier.weight(1f).fillMaxWidth().padding(16.dp)
                    .border(1.dp, GroveTheme.colors.hairline, RoundedCornerShape(Radius.panel)),
            )
        } else {
            Text("What should it open?", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(16.dp))
            BasicTextField(
                query,
                { query = it },
                singleLine = true,
                textStyle = MossType.prompt.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(GroveTheme.colors.accent),
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .height(56.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(Radius.control))
                    .border(2.dp, GroveTheme.colors.accent, RoundedCornerShape(Radius.control))
                    .padding(16.dp),
            )
            Column(Modifier.weight(1f)) {
                rank(query, m.entries, emptyMap()).take(8).forEach { hit ->
                    SettingsRow(hit.entry.label) {
                        m.saveBinding(Binding(hit.entry.id, samples.toList(), hit.entry.id))
                        m.page = Page.Gestures
                    }
                }
            }
        }
    }
}

