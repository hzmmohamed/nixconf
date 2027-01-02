package nixconf.moss

import android.app.role.RoleManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import nixconf.moss.ui.SnackLine
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nixconf.moss.model.AppEntry
import nixconf.moss.model.Entry
import nixconf.moss.model.msToNextMinute
import nixconf.moss.ui.AliasDialog
import nixconf.moss.ui.AppsScreen
import nixconf.moss.ui.Backdrop
import nixconf.moss.ui.DaySheet
import nixconf.moss.ui.DeviceSheet
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import nixconf.moss.ui.GesturesScreen
import nixconf.moss.ui.HelpScreen
import nixconf.moss.ui.HomeActions
import nixconf.moss.ui.HomeScreen
import nixconf.moss.ui.HomeUi
import nixconf.moss.ui.MossTheme
import nixconf.moss.ui.RecordScreen
import nixconf.moss.ui.ReplaceDialog
import nixconf.moss.ui.SettingsScreen

/** The home screen. Back on home does nothing (it is the bottom of every task). */
class HomeActivity : ComponentActivity() {
    private lateinit var model: HomeModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        model = MossState.get(this).also { it.start() }
        // While home is visible, the clock and the hints' staleness move on each minute.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(msToNextMinute(System.currentTimeMillis()))
                    model.updateClock()
                    model.repo.tick()
                }
            }
        }
        setContent { MossTheme { Root(model) } }
    }

    override fun onResume() {
        super.onResume()
        model.onShown()
        model.media.resume()
        // Agent notifications: back up if HyperOS stopped the listener (no-op when running).
        nixconf.moss.data.AgentPushService.start(this)
    }

    override fun onPause() {
        super.onPause()
        model.media.pause()
    }

    override fun onStop() {
        super.onStop()
        // Leaving for another app: open quiet next time, but keep a settings page (the user may
        // be coming back from system settings). A theme switch also stops: keep everything then.
        if (!isChangingConfigurations) {
            val page = model.page
            model.onHidden()
            model.page = page
        }
    }

    /** Home pressed while Moss shows: back to the quiet page. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) model.reset()
    }
}

/** The paper by the sun (21A): the surface mixed with an existing role, never a new colour. */
@Composable
private fun sunPaper(tone: nixconf.moss.model.SunTone): androidx.compose.ui.graphics.Color? {
    val cs = androidx.compose.material3.MaterialTheme.colorScheme
    val dark = cs.surface.luminance() < 0.5f
    val (tint, t) = nixconf.moss.model.sunTint(tone, dark) ?: return null
    val with = when (tint) {
        nixconf.moss.model.Tint.INFO -> nixconf.core.ui.GroveTheme.colors.info
        nixconf.moss.model.Tint.WARNING -> nixconf.core.ui.GroveTheme.colors.warning
        nixconf.moss.model.Tint.INVERSE -> cs.inverseSurface
    }
    return androidx.compose.ui.graphics.Color(nixconf.moss.model.mixRgb(cs.surface.toArgb(), with.toArgb(), t))
}

@Composable
private fun Root(m: HomeModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val role = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        m.onShown()
        // Cancelled, auto-denied or suppressed by the OEM: the system's own picker (review M3).
        if (!m.isHome) m.openSystem(Settings.ACTION_HOME_SETTINGS)
    }
    val becomeHome = {
        val rm = context.getSystemService(RoleManager::class.java)
        if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
            role.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME))
        } else {
            m.openSystem(Settings.ACTION_HOME_SETTINGS)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(m::setOwnImage) }
    val pickImage = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    var aliasFor by remember { mutableStateOf<AppEntry?>(null) }
    var replaceWith by remember { mutableStateOf<Entry?>(null) }

    val snackAction = {
        val s = m.snack
        m.dismissSnack()
        s?.onAction?.invoke()
        Unit
    }
    if (m.page != Page.Home) {
        // Snackbars (Undo, errors) on every page, not only home (review I1).
        Box(Modifier.fillMaxSize()) {
            when (m.page) {
                Page.Settings -> SettingsScreen(m, becomeHome, pickImage)
                Page.Gestures -> GesturesScreen(m)
                Page.Record -> RecordScreen(m)
                Page.Apps -> AppsScreen(m)
                Page.Help -> HelpScreen(m)
                Page.Home -> Unit
            }
            m.snack?.let {
                Box(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 8.dp)) {
                    SnackLine(it, snackAction)
                }
            }
        }
    }
    when (m.page) {
        Page.Settings, Page.Gestures, Page.Record, Page.Apps, Page.Help -> Unit
        Page.Home -> Box {
            BackHandler(enabled = m.sheet || m.daySheetOpen || m.searching || m.query.isNotEmpty()) {
                when {
                    m.sheet -> m.closeSheet()
                    m.daySheetOpen -> m.closeDay()
                    else -> {
                        m.updateQuery("")
                        m.searching = false
                    }
                }
            }
            HomeScreen(
                HomeUi(
                    clock = m.clock,
                    hints = m.hintList,
                    favourites = m.favouriteEntries,
                    query = m.query,
                    searching = m.searching,
                    hits = if (m.searching) m.hits else emptyList(),
                    drawerApps = m.drawerApps,
                    searchHint = if (m.searchKinds.size <= 1) "Search apps" else "Search apps and more",
                    brightness = m.brightnessShown,
                    brightnessText = m.brightnessText,
                    plate = m.plate,
                    feedback = m.gestureFeedback,
                    armed = m.armed,
                    snack = m.snack,
                    isHome = m.isHome,
                    full = m.isFull,
                    nowPlaying = m.media.track,
                    human = m.human,
                    suffix = m.suffix,
                    clockWeather = m.clockWeather,
                    paper = sunPaper(m.sunTone),
                    answer = if (m.searching) m.answerFor(m.query) else null,
                ),
                HomeActions(
                    onQuery = m::updateQuery,
                    onSearch = {
                        if (!it) m.updateQuery("")
                        m.searching = it
                    },
                    onOpen = m::open,
                    onHintTap = m::tapHint,
                    onHint = m::openHint,
                    onClock = m::openClock,
                    onSwipeDown = m::swipeDown,
                    onDrawerOpened = m::onDrawerOpened,
                    onBrightnessBegin = m::brightnessBegin,
                    onBrightness = m::brightnessTo,
                    onBrightnessEnd = m::brightnessEnd,
                    onBrightnessAuto = m::brightnessAuto,
                    onStroke = m::onStroke,
                    onLongPress = { m.page = Page.Settings },
                    onDoubleTap = m::lock,
                    onPlateShown = { m.plate = null },
                    onFavourite = m::toggleFavourite,
                    onMove = m::moveFavourite,
                    onHide = m::hide,
                    onInfo = m::appInfo,
                    onAlias = { e -> aliasFor = e as? AppEntry },
                    onReplace = { e -> replaceWith = e },
                    onManage = { m.page = Page.Apps },
                    onBecomeHome = becomeHome,
                    isFavourite = { it in m.favouriteIds },
                    onSnackAction = snackAction,
                    onMedia = m.media::act,
                    onHuman = m::tapHuman,
                    onHumanRest = m::restHuman,
                    onSuffix = m::openDay,
                ),
                backdrop = { Backdrop(m.background, m.wallpapers.dailyFile, m.wallpapers.ownFile, m.wallpaperVersion) },
            )
            if (m.daySheetOpen) {
                DaySheet(m.dayLines, if (m.place != null) nixconf.moss.data.WEATHER_CREDIT else null, onClose = m::closeDay)
            }
            if (m.sheet) {
                DeviceSheet(
                    m.deviceList,
                    m.checkedAt,
                    onRow = { m.hostMenu = it.name },
                    onClose = m::closeSheet,
                    menuFor = m.hostMenu,
                    actions = m::actionsFor,
                    onAction = {
                        // wake stays on the sheet: its row says "waking…"
                        if (!(nixconf.moss.model.needsConfirm(it) && m.armed != it.id) && it.spec !is nixconf.moss.model.CommandSpec.Wake) m.closeSheet()
                        m.open(it)
                    },
                    onMenuClose = { m.hostMenu = null },
                    checking = m.checking,
                )
            }
        }
    }
    aliasFor?.let { e ->
        AliasDialog(e, m.aliases[e.id], onSave = { m.setAlias(e.id, it); aliasFor = null }, onDismiss = { aliasFor = null })
    }
    replaceWith?.let { e ->
        ReplaceDialog(e, m.favouriteEntries, onPick = { old -> m.replaceFavourite(old.id, e.id); replaceWith = null }, onDismiss = { replaceWith = null })
    }
}
