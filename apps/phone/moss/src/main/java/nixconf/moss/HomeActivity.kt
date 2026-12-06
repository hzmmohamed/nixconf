package nixconf.moss

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nixconf.moss.model.msToNextMinute
import nixconf.moss.ui.DeviceSheet
import nixconf.moss.ui.GesturesScreen
import nixconf.moss.ui.HomeActions
import nixconf.moss.ui.HomeScreen
import nixconf.moss.ui.HomeUi
import nixconf.moss.ui.MossTheme
import nixconf.moss.ui.RecordScreen
import nixconf.moss.ui.SettingsScreen

/** The home screen. Back on home does nothing (it is the bottom of every task). */
class HomeActivity : ComponentActivity() {
    private lateinit var model: HomeModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        model = HomeModel(applicationContext, lifecycleScope).also { it.start() }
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
    }

    /** Home pressed while Moss shows: back to the quiet page. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) model.reset()
    }

    override fun onDestroy() {
        model.stop()
        super.onDestroy()
    }
}

@androidx.compose.runtime.Composable
private fun Root(m: HomeModel) {
    when (m.page) {
        Page.Settings -> SettingsScreen(m)
        Page.Gestures -> GesturesScreen(m)
        Page.Record -> RecordScreen(m)
        Page.Home -> Box {
            BackHandler {
                when {
                    m.sheet -> {
                        m.sheet = false
                        m.hostMenu = null
                    }
                    m.searching -> {
                        m.query = ""
                        m.searching = false
                    }
                }
            }
            HomeScreen(
                HomeUi(m.clock, m.hintList, m.favouriteEntries, m.query, m.searching, if (m.searching) m.hits else emptyList(), m.plate),
                HomeActions(
                    onQuery = { m.query = it },
                    onSearch = { m.searching = it },
                    onOpen = m::open,
                    onHint = m::openHint,
                    onSheet = { m.sheet = true },
                    onStroke = m::onStroke,
                    onDoubleTap = m::lock,
                    onLongPress = { m.page = Page.Settings },
                    onPlateShown = { m.plate = null },
                    onFavourite = m::toggleFavourite,
                    onMoveUp = m::moveFavouriteUp,
                    onHide = m::hide,
                    isFavourite = { it in m.favouriteIds },
                ),
            )
            if (m.sheet) {
                DeviceSheet(
                    m.deviceList,
                    m.checkedAt,
                    onRow = { m.hostMenu = it.name },
                    onClose = {
                        m.sheet = false
                        m.hostMenu = null
                    },
                    menuFor = m.hostMenu,
                    actions = m::actionsFor,
                    onAction = {
                        m.hostMenu = null
                        m.sheet = false
                        m.open(it)
                    },
                    onMenuClose = { m.hostMenu = null },
                )
            }
        }
    }
}
