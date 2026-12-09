package nixconf.moss.ui

import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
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
import nixconf.moss.Page
import nixconf.moss.launch.TERMUX_PERMISSION
import nixconf.moss.model.AppEntry
import nixconf.moss.model.Background
import nixconf.moss.model.Binding
import nixconf.moss.model.Entry
import nixconf.moss.model.GestureFeedback
import nixconf.moss.model.Kind
import nixconf.moss.model.Pt
import nixconf.moss.model.Recognizer
import nixconf.moss.model.SearchKind
import nixconf.moss.model.Template
import nixconf.moss.model.kindLabel
import nixconf.moss.model.normalise
import nixconf.moss.model.rank

@Composable
private fun Section(title: String) = Text(
    title,
    style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp),
)

/** Settings: setup checklist, home and hidden, gestures, background, day clock, Syncthing key. */
@Composable
fun SettingsScreen(m: HomeModel, onBecomeHome: () -> Unit, onPickImage: () -> Unit) {
    val context = LocalContext.current
    BackHandler { m.page = Page.Home }
    var tick by remember { mutableStateOf(0) } // re-read prefs after an edit
    var termux by remember { mutableStateOf(context.checkSelfPermission(TERMUX_PERMISSION) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        termux = granted
        if (!granted) m.openAppDetails()
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(m::addFolder) }
    var calendar by remember { mutableStateOf(context.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) }
    val askCalendar = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        calendar = granted
        if (granted) m.refreshAmbient(net = false) else m.openAppDetails()
    }
    var notify by remember(m.page) { mutableStateOf(context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notify = granted
        if (!granted) m.openAppDetails()
    }
    Screen(topBar = { TopBar("Moss", nav = NavIcon.Back, navLabel = "Back", onNav = { m.page = Page.Home }) }) {
        tick.let {}
        Section("Setup")
        SettingsRow(
            "Home app",
            supporting = if (m.isHome) "Moss is the home app" else "Another app is home: tap to choose Moss",
            supportingColor = if (m.isHome) Color.Unspecified else GroveTheme.colors.warning,
            trailing = SettingsTrailing.Chevron,
        ) { if (m.isHome) m.openSystem(Settings.ACTION_HOME_SETTINGS) else onBecomeHome() }
        SettingsRow(
            "Run commands in Termux",
            supporting = if (termux) {
                "Allowed. Termux also needs allow-external-apps = true"
            } else {
                "Not allowed yet: tap to allow. Installed Termux after Moss? Reinstall Moss once"
            },
            supportingColor = if (termux) Color.Unspecified else GroveTheme.colors.warning,
            trailing = SettingsTrailing.Chevron,
        ) { if (termux) m.openAppDetails() else ask.launch(TERMUX_PERMISSION) }
        val lock = remember(tick) { m.lockState() }
        SettingsRow(
            "Lock on double tap",
            supporting = when (lock) {
                nixconf.moss.model.LockState.READY -> "On: double tap the empty middle of home"
                nixconf.moss.model.LockState.OFF -> "Moss Lock is installed: turn on \"Moss: lock on double tap\" in Accessibility"
                nixconf.moss.model.LockState.MISSING -> "Needs the Moss Lock companion, installed once over adb (phone-app install moss-lock)"
            },
            supportingColor = if (lock == nixconf.moss.model.LockState.READY) Color.Unspecified else GroveTheme.colors.warning,
            trailing = SettingsTrailing.Chevron,
        ) { if (lock == nixconf.moss.model.LockState.OFF) m.openSystem(Settings.ACTION_ACCESSIBILITY_SETTINGS) else tick++ }
        // Re-read when Settings shows again (the user comes back from the system page).
        val bright = remember(tick, m.page) { m.brightness.canWrite() }
        SettingsRow(
            "Brightness from home",
            supporting = if (bright) "Allowed: slide two fingers up or down on home" else "Not allowed yet: tap, then allow \"Modify system settings\"",
            supportingColor = if (bright) Color.Unspecified else GroveTheme.colors.warning,
            trailing = SettingsTrailing.Chevron,
        ) {
            m.openSystem(Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))
            tick++
        }
        if (bright) {
            val now = remember(tick, m.page) { m.brightness.raw() }
            SettingsRow(
                "Brightness top",
                supporting = "Now ${now ?: "?"} of ${m.brightness.max} (" + (if (m.brightness.learned) "learned" else "Android's figure") +
                    "). If the slide on home jumps or stalls: pull the system slider to full, come back, tap here.",
                trailing = SettingsTrailing.Value("Learn"),
            ) {
                m.learnBrightnessTop()
                tick++
            }
        }
        SettingsRow("How Moss works", trailing = SettingsTrailing.Chevron) { m.page = Page.Help }

        Section("Agent notifications")
        SettingsRow(
            "Agent notifications",
            supporting = if (m.agentPushes) {
                "On: a T3 / Claude thread on any host needs input or is done, a host is up or hot. Over the tailnet, from butternut"
            } else {
                "Off: Moss doesn't listen"
            },
            trailing = SettingsTrailing.Toggle(m.agentPushes) { on ->
                m.chooseAgentPushes(on)
                if (on && !notify) askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            },
        )
        if (m.agentPushes) {
            if (!notify) {
                SettingsRow(
                    "Allow notifications",
                    supporting = "Not allowed yet: tap to allow, or Moss listens and shows nothing",
                    supportingColor = GroveTheme.colors.warning,
                    trailing = SettingsTrailing.Chevron,
                ) { askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
            }
            val exempt = remember(tick, m.page) { m.batteryExempt() }
            SettingsRow(
                "Keep listening in the background",
                supporting = if (exempt) {
                    "Allowed. On HyperOS also keep Autostart on in Moss's app info (tap)"
                } else {
                    "HyperOS stops the listener after a while, so pushes stop when the phone is idle: tap to let Moss run (battery optimisation off)"
                },
                supportingColor = if (exempt) Color.Unspecified else GroveTheme.colors.warning,
                trailing = SettingsTrailing.Chevron,
            ) {
                m.askBatteryExempt()
                tick++
            }
        }

        Section("Home")
        SettingsRow("Apps on home and hidden", supporting = "${m.favouriteEntries.size} of 6 on home · ${m.hidden.size} hidden", trailing = SettingsTrailing.Chevron) { m.page = Page.Apps }
        NowPlayingRow { m.openSystem(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }

        Section("Search shows")
        Text(
            "The A–Z list is always apps. These choose what typing finds too. help, apps, dev, n, sun, w, day, cal and moss always work.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        SearchKind.entries.forEach { k ->
            val on = k in m.searchKinds
            SettingsRow(
                k.label,
                supporting = k.explain,
                trailing = if (k == SearchKind.APPS) SettingsTrailing.Value("Always") else SettingsTrailing.Toggle(on) { m.setSearchKind(k, it) },
            )
        }
        if (SearchKind.FILES in m.searchKinds) {
            m.fileFolders.forEach { f ->
                SettingsRow(m.folderName(f), supporting = "Searched by file name · tap to remove") { m.removeFolder(f) }
            }
            SettingsRow("Add a folder", supporting = "Android's folder picker: Moss reads only what you pick", trailing = SettingsTrailing.Chevron) { folder.launch(null) }
        }

        Section("Gestures")
        SettingsRow("Gestures", supporting = "${m.bindings.size} drawn shapes", trailing = SettingsTrailing.Chevron) { m.page = Page.Gestures }
        SettingsRow("While drawing", supporting = m.gestureFeedback.label, trailing = SettingsTrailing.Value("Change")) {
            val all = GestureFeedback.entries
            m.setFeedback(all[(all.indexOf(m.gestureFeedback) + 1) % all.size])
        }

        Section("Background")
        Background.entries.forEach { b ->
            val on = m.background == b
            SettingsRow(
                b.label,
                supporting = when (b) {
                    Background.PAPER -> "Flat paper (default)"
                    Background.GRAIN -> "Fine paper grain"
                    Background.CONTOURS -> "Faint contour lines"
                    Background.DUSK -> "A grainy gradient, cool above and warm below · new each day"
                    Background.MIST -> "Warped noise drifting like mist, two hues pooling · new each day"
                    Background.FLOW -> "Particle paths along a flow field, in moss · new each day"
                    Background.RIDGES -> "Stacked ridgelines under a low sun · new each day"
                    Background.HALFTONE -> "A rotated dot screen swelling across the page · new each day"
                    Background.TERRACES -> "Terraced noise like a riso topo map · new each day"
                    Background.SILT -> "Strands of grain, thread at one end, smoke at the other · new each day"
                    Background.SILT_DYED -> "The same strands, each dyed its own colour · new each day"
                    Background.ATTRACTOR -> "Dust counted on a strange attractor · new each day"
                    Background.AURA -> "A grainy mesh gradient in four hues · new each day"
                    Background.AFTERGLOW -> "A sun sinking into haze made of grain · new each day"
                    Background.LICHEN -> "Colonies grow a ring a day, on a new rock each month"
                    Background.SUMINAGASHI -> "Floating-ink rings from one stone, dragged by two strokes · new each day"
                    Background.DAILY -> m.wallpapers.dailyCredit?.let { "Wikimedia's featured picture · $it" } ?: "Wikimedia's featured picture, open licences only, printed faintly"
                    Background.OWN -> "A photo you pick, printed faintly"
                },
                trailing = if (on) SettingsTrailing.Value("✓") else SettingsTrailing.None,
                modifier = Modifier.semantics { stateDescription = if (on) "selected" else "not selected" },
            ) { if (b == Background.OWN) onPickImage() else m.chooseBackground(b) }
        }
        SettingsRow("Match the system wallpaper", supporting = "Set it to flat paper: recents and app switches stay calm") { m.matchSystemWallpaper() }

        Section("Day clock")
        val clock = m.prefs.clock
        fun pick(t: LocalTime, set: (LocalTime) -> Unit) =
            TimePickerDialog(context, { _, h, min -> set(LocalTime.of(h, min)); tick++; m.updateClock() }, t.hour, t.minute, true).show()
        SettingsRow("From", trailing = SettingsTrailing.Value(clock.from.toString())) { pick(clock.from) { m.prefs.clock = m.prefs.clock.copy(from = it) } }
        SettingsRow("Until", trailing = SettingsTrailing.Value(clock.to.toString())) { pick(clock.to) { m.prefs.clock = m.prefs.clock.copy(to = it) } }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DayOfWeek.entries.forEach { d ->
                val on = d in clock.days
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .background(if (on) MaterialTheme.colorScheme.inverseSurface else MaterialTheme.colorScheme.surface, RoundedCornerShape(Radius.control))
                        .border(1.dp, GroveTheme.colors.hairline, RoundedCornerShape(Radius.control))
                        .clickable(role = Role.Checkbox, onClickLabel = d.getDisplayName(TextStyle.FULL, Locale.getDefault())) {
                            m.prefs.clock = clock.copy(days = if (on) clock.days - d else clock.days + d)
                            tick++
                            m.updateClock()
                        }
                        .semantics { stateDescription = (if (on) "on, " else "off, ") + d.getDisplayName(TextStyle.FULL, Locale.getDefault()) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        d.getDisplayName(TextStyle.SHORT, Locale.getDefault()).take(2),
                        color = if (on) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        Section("Weather and sun")
        Text(
            "Typed once, rounded to about 10 km; no GPS. Moss asks Open-Meteo for this place when home shows and its weather is over an hour old, never in the background.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        var city by remember { mutableStateOf("") }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                m.place?.let { "${it.name} · ${"%.1f".format(Locale.ROOT, it.lat)}, ${"%.1f".format(Locale.ROOT, it.lon)}" } ?: "Off: type a city, or \"lat, lon\", then Go",
                style = MaterialTheme.typography.bodyMedium,
            )
            BasicTextField(
                city,
                { city = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(GroveTheme.colors.accent),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Go),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = {
                    m.setPlace(city)
                    city = ""
                }),
                modifier = Modifier
                    .padding(vertical = 8.dp)
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(Radius.control))
                    .border(1.dp, GroveTheme.colors.hairline, RoundedCornerShape(Radius.control))
                    .padding(12.dp)
                    .semantics { contentDescription = "City for weather and sun times" },
            )
        }
        if (m.place != null) {
            SettingsRow("Turn weather off", supporting = "Forget the place and its weather") { m.setPlace("") }
            SettingsRow("Weather on home", supporting = m.weatherOnHome.label, trailing = SettingsTrailing.Value("Change")) {
                val all = nixconf.moss.model.WeatherOnHome.entries
                m.chooseWeatherOnHome(all[(all.indexOf(m.weatherOnHome) + 1) % all.size])
            }
            SettingsRow(
                "Paper follows the sun",
                supporting = "A touch cooler after sunrise, warmer before sunset, darker at night",
                trailing = SettingsTrailing.Toggle(m.sunPaper) { m.chooseSunPaper(it) },
            )
        }
        SettingsRow(nixconf.moss.data.WEATHER_CREDIT, supporting = "open-meteo.com · free for non-commercial use", trailing = SettingsTrailing.Chevron) {
            m.openSystem(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://open-meteo.com/"))
        }

        Section("Day")
        SettingsRow(
            "Calendar",
            supporting = (if (calendar) "On: today's events in the day sheet (day, cal), the next in the clock line the hour before. " else "Off: tap to allow. ") +
                "From Google Calendar and Outlook (turn on Sync calendars in Outlook) — read on this phone only",
            trailing = SettingsTrailing.Chevron,
        ) { if (calendar) m.openAppDetails() else askCalendar.launch(android.Manifest.permission.READ_CALENDAR) }
        if (calendar) {
            val off = remember(tick) { m.prefs.calendarsOff }
            remember(tick, m.page) { m.calendars() }.forEach { cal ->
                SettingsRow(cal.name, supporting = cal.account.takeIf { it.isNotEmpty() && it != cal.name }, trailing = SettingsTrailing.Toggle(cal.key !in off) { m.setCalendarOn(cal.key, it); tick++ })
            }
        }
        val diary = remember(tick, m.page) { m.diaryStatus() }
        SettingsRow(
            "Diary nudge from Grove",
            supporting = when {
                diary == null -> "Grove isn't installed, or is signed with another key: no \"nothing written today\""
                diary.nudgeAt == null -> "Grove's daily nudge is off, so Moss stays quiet too"
                else -> "\"nothing written today\" after ${diary.nudgeAt}, until you write"
            },
        )
        var immich by remember { mutableStateOf(m.prefs.immichKey) }
        var revealImmich by remember { mutableStateOf(false) }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                "Immich API key for \"on this day\" in the morning (Immich → Account settings → API keys, permission memory.read only). Moss keeps the year and the number of photos.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!revealImmich && immich.isNotEmpty()) {
                Text(
                    "••••" + immich.takeLast(4) + " · tap to edit",
                    style = GroveTheme.mono,
                    modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth().heightIn(min = 48.dp).clickable { revealImmich = true }.padding(vertical = 12.dp),
                )
            } else {
                BasicTextField(
                    immich,
                    { immich = it; m.setImmichKey(it) },
                    singleLine = true,
                    textStyle = GroveTheme.mono.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(GroveTheme.colors.accent),
                    modifier = Modifier
                        .padding(vertical = 8.dp)
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(Radius.control))
                        .border(1.dp, GroveTheme.colors.hairline, RoundedCornerShape(Radius.control))
                        .padding(12.dp)
                        .semantics { contentDescription = "Immich API key" },
                )
            }
        }

        Section("Syncthing")
        var key by remember { mutableStateOf(m.prefs.syncthingKey) }
        var reveal by remember { mutableStateOf(false) }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("API key (Syncthing-Fork → Settings → API key), for the \"sync behind\" hint", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!reveal && key.isNotEmpty()) {
                // Masked until tapped (audit F34).
                Text(
                    "••••" + key.takeLast(4) + " · tap to edit",
                    style = GroveTheme.mono,
                    modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth().heightIn(min = 48.dp).clickable { reveal = true }.padding(vertical = 12.dp),
                )
            } else {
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
        }
    }
}

/**
 * Apps on home and hidden (decision 6B): home's six on top with Move up/down, every entry A–Z
 * below with a filter. The chip sets what a tap does: Home toggles membership, Hidden toggles hiding.
 */
@Composable
fun AppsScreen(m: HomeModel) {
    BackHandler { m.page = Page.Home }
    var mode by remember { mutableStateOf(Kind.APP to true) } // second: true = Home, false = Hidden
    var filter by remember { mutableStateOf("") }
    val homeMode = mode.second
    Screen(scroll = false, topBar = { TopBar("Apps", nav = NavIcon.Back, navLabel = "Back", onNav = { m.page = Page.Home }) }) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Home", homeMode) { mode = Kind.APP to true }
            Chip("Hidden", !homeMode) { mode = Kind.APP to false }
        }
        Text(
            if (homeMode) "Tap to put an app on home or take it off. ${m.favouriteEntries.size} of 6." else "Tap to hide an app from search, or show it again.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        val all = m.entries.filter { if (homeMode) it.kind == Kind.APP || it.kind == Kind.SHORTCUT || it.kind == Kind.COMMAND else it.kind == Kind.APP }
            .filter { filter.isBlank() || it.label.contains(filter.trim(), ignoreCase = true) }
            .sortedBy { it.label.lowercase(Locale.getDefault()) }
        LazyColumn(Modifier.weight(1f)) {
            if (homeMode && filter.isBlank()) {
                item { Section("On home") }
                items(m.favouriteEntries, key = { "home:" + it.id }) { e ->
                    val i = m.favouriteEntries.indexOf(e)
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(e.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        if (i > 0) TextButton(onClick = { m.moveFavourite(e.id, -1) }) { Text("Up") }
                        if (i < m.favouriteEntries.size - 1) TextButton(onClick = { m.moveFavourite(e.id, 1) }) { Text("Down") }
                        TextButton(onClick = { m.toggleFavourite(e.id) }) { Text("Remove") }
                    }
                }
                item { Section("Everything") }
            }
            items(all, key = { it.id }) { e ->
                val onHome = e.id in m.favouriteIds
                val isHidden = e.id in m.hidden
                val tag = when {
                    homeMode && onHome -> "on home"
                    homeMode && m.isFull -> "home full"
                    !homeMode && isHidden -> "hidden"
                    else -> null
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable {
                            if (homeMode) m.toggleFavourite(e.id) else if (isHidden) m.unhide(e.id) else m.hide(e.id)
                        }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        e.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (!homeMode && isHidden) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(kindLabel(e), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    tag?.let {
                        val strong = it == "on home" || it == "hidden"
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (strong) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .background(if (strong) MaterialTheme.colorScheme.inverseSurface else Color.Transparent, RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
        BasicTextField(
            filter,
            { filter = it },
            singleLine = true,
            textStyle = MossType.prompt.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(GroveTheme.colors.accent),
            modifier = Modifier.padding(16.dp).fillMaxWidth(),
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(Radius.control))
                        .border(1.dp, GroveTheme.colors.hairline, RoundedCornerShape(Radius.control))
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (filter.isEmpty()) Text("Filter", style = MossType.prompt, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    inner()
                }
            },
        )
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        (if (selected) "✓ " else "") + label,
        color = if (selected) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier
            .heightIn(min = 40.dp)
            .background(if (selected) MaterialTheme.colorScheme.inverseSurface else MaterialTheme.colorScheme.surface, RoundedCornerShape(Radius.control))
            .border(1.dp, GroveTheme.colors.hairline, RoundedCornerShape(Radius.control))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

/** How Moss works, in six lines (audit F14). */
@Composable
fun HelpScreen(m: HomeModel) {
    BackHandler { m.page = Page.Home }
    Screen(topBar = { TopBar("How Moss works", nav = NavIcon.Back, navLabel = "Back", onNav = { m.page = Page.Home }) }) {
        listOf(
            "Apps" to "Swipe up anywhere: every app A to Z, search on top. Type to filter; Go opens the top row. Scroll to hide the keyboard; swipe down or Back to close.",
            "Search" to "Settings → Search shows adds shortcuts, devices, commands (ssh b, t3, kp…), remote actions, kp <words> for KeePassDX and file names.",
            "Keep" to "Long-press an app's name: add to home, alias, app info, hide. Long-press a home app to move or remove it.",
            "Notifications" to "Swipe down anywhere on home.",
            "Draw" to "Draw a shape anywhere on home to open its app (a straight line up or down is a swipe). Settings → Gestures records new ones.",
            "Brightness" to "Slide two fingers up or down anywhere on home; flick up for max; two-finger double tap for auto. sun goes to max and back.",
            "Look" to "Hints on the right appear only when something matters. Tap one for every device; long-press for what it's about.",
            "Devices" to "Tap a hint, or type dev, for every device and its actions. More than three hints fold into \"+N more\".",
            "Day" to "Type day (or w) for the day: weather, sun, what's next, the diary. w and sun answer inline as you type. The line above your apps says one thing at a time: tap it to act, swipe it away for today.",
            "Lock" to "Double tap empty space (needs the Moss Lock companion; see Settings).",
            "Settings" to "Long-press empty space, or type moss.",
        ).forEach { (t, d) ->
            SettingsRow(t, supporting = d)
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

/** The spec's suggested shapes (§5.5), offered while no gesture exists (audit F15). */
private val SUGGESTED = listOf("Y" to "YouTube", "S" to "ssh butternut", "G" to "Grove: record", "M" to "Maps")

@Composable
fun GesturesScreen(m: HomeModel) {
    BackHandler { m.page = Page.Settings }
    Screen(topBar = { TopBar("Gestures", nav = NavIcon.Back, navLabel = "Back", onNav = { m.page = Page.Settings }) }) {
        Text(
            "Draw in the empty middle of home. Tap a gesture to remove it.",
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
        if (m.bindings.isEmpty()) {
            SUGGESTED.forEach { (letter, label) ->
                val target = m.entries.firstOrNull { it.label.equals(label, ignoreCase = true) }
                if (target != null) {
                    SettingsRow("Suggested: $letter for $label", supporting = "Draw it twice to keep it", trailing = SettingsTrailing.Chevron) {
                        m.recordTarget = target.id
                        m.page = Page.Record
                    }
                }
            }
        }
        SettingsRow("Draw a new gesture", trailing = SettingsTrailing.Chevron) {
            m.recordTarget = null
            m.page = Page.Record
        }
    }
}

/** Record a gesture: draw it twice (the two must agree), then choose what it opens (audit F28). */
@Composable
fun RecordScreen(m: HomeModel) {
    BackHandler { m.page = Page.Gestures }
    val samples = remember { mutableStateListOf<List<Pt>>() }
    var query by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    val density = LocalDensity.current.density
    val preset = m.recordTarget?.let { m.entryFor(it) }
    fun save(target: Entry) {
        m.saveBinding(Binding(target.id, samples.toList(), target.id))
        m.recordTarget = null
        m.page = Page.Gestures
        m.showSnack("Gesture saved for ${target.label}")
    }
    Screen(scroll = false, topBar = { TopBar("New gesture", nav = NavIcon.Back, navLabel = "Back", onNav = { m.page = Page.Gestures }) }) {
        if (samples.size < 2) {
            Text(
                note ?: when {
                    samples.isEmpty() && preset != null -> "Draw the shape for ${preset.label}."
                    samples.isEmpty() -> "Draw the shape below."
                    else -> "Once more, the same way."
                },
                style = MaterialTheme.typography.bodyLarge,
                color = if (note != null) GroveTheme.colors.warning else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(16.dp),
            )
            GestureCanvas(
                act = CanvasActions(
                onStroke = { stroke ->
                    if (samples.isEmpty()) {
                        val clash = m.clashWith(stroke, density)
                        note = clash?.let { "Close to the shape for ${it.label}: it may open that instead." }
                        samples.add(stroke)
                    } else {
                        val agree = Recognizer(listOf(Template("first", samples[0]))).recognise(stroke, density) != null
                        if (agree) {
                            samples.add(stroke)
                            note = null
                            if (preset != null) save(preset)
                        } else {
                            note = "Those two differ. Draw it again."
                            samples.clear()
                        }
                    }
                    true
                },
                // A straight line up or down is a swipe on home: it can't be a shape (design/moss-drawer).
                onSwipe = { note = "A straight line up or down is a swipe on home. Draw a shape that turns." },
                onPeek = {},
                onPeekCancel = {},
                onDoubleTap = {},
                onLongPress = {},
                onBrightnessBegin = { null },
                onBrightness = {},
                onBrightnessEnd = {},
                onBrightnessAuto = {},
                ),
                plate = null,
                onPlateShown = {},
                feedback = GestureFeedback.INK,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(16.dp)
                    .border(1.dp, GroveTheme.colors.hairline, RoundedCornerShape(Radius.panel)),
            )
        } else {
            Text("What should it open?", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(16.dp))
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            BasicTextField(
                query,
                { query = it },
                singleLine = true,
                textStyle = MossType.prompt.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(GroveTheme.colors.accent),
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth().focusRequester(focus),
                decorationBox = { inner ->
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(Radius.control))
                            .border(2.dp, GroveTheme.colors.accent, RoundedCornerShape(Radius.control))
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (query.isEmpty()) Text("Type an app or command", style = MossType.prompt, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        inner()
                    }
                },
            )
            val list = if (query.isBlank()) m.favouriteEntries else rank(query, m.entries, emptyMap()).map { it.entry }
            Column(Modifier.weight(1f)) {
                list.take(8).forEach { e -> SettingsRow(e.label, supporting = kindLabel(e)) { save(e) } }
            }
        }
    }
}

/** Alias for an app (audit F19): a short word that wins search. */
@Composable
fun AliasDialog(e: AppEntry, current: String?, onSave: (String?) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(current.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Alias for ${e.label}") },
        text = {
            BasicTextField(
                text,
                { text = it.take(12) },
                singleLine = true,
                textStyle = GroveTheme.mono.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(GroveTheme.colors.accent),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .border(2.dp, GroveTheme.colors.accent, RoundedCornerShape(Radius.control)).padding(12.dp),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { onSave(null) }) { Text("Clear") } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
    )
}

/** Home is full: choose which of the six to replace (decision 6C). */
@Composable
fun ReplaceDialog(newcomer: Entry, home: List<Entry>, onPick: (Entry) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Replace on home with ${newcomer.label}") },
        text = {
            Column {
                home.forEach { e ->
                    Text(e.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick(e) }.padding(vertical = 12.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
    )
}
