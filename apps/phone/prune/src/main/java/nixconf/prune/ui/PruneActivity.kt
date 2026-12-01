package nixconf.prune.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import nixconf.core.ui.GroveTheme
import nixconf.prune.Access
import nixconf.prune.DebugHooks
import nixconf.prune.Prune
import nixconf.prune.Scanner

/** Prune's screens. Setup until both kinds of access are there, then Review. */
enum class Page { Review, Changes, Settings }

class PruneActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prune.init(this)
        // Edge to edge on paper, as Grove (EdgeToEdge.kt): transparent bars, icons by mode.
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        setContent { GroveTheme { Root() } }
        DebugHooks.handle(this, intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        DebugHooks.handle(this, intent)
    }

    override fun onResume() {
        super.onResume()
        Prune.refreshAccess()
    }
}

@Composable
private fun Root() {
    val ui by Prune.ui.collectAsState()
    val context = LocalContext.current
    var page by rememberSaveable { mutableStateOf(Page.Review) }
    var linkError by remember { mutableStateOf<String?>(null) }
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { Prune.refreshAccess() }

    if (!ui.ready) {
        SetupScreen(
            ui = ui,
            linkError = linkError,
            onOpenAccess = { context.startActivity(Access.listenerSettings()) },
            onCopy = { copy(context, it) },
            onLink = {
                linkError = null
                Access.linkDevice(
                    context,
                    launch = { chooser.launch(IntentSenderRequest.Builder(it).build()) },
                    done = { err ->
                        linkError = err
                        Prune.refreshAccess()
                    },
                )
            },
            onCheck = { Prune.refreshAccess() },
        )
        return
    }

    BackHandler(enabled = page != Page.Review) { page = Page.Review }
    when (page) {
        Page.Review -> ReviewScreen(
            ui = ui,
            onChanges = { page = Page.Changes },
            onSettings = { page = Page.Settings },
            onOpenApp = { context.startActivity(Scanner.appSettings(it)) },
        )
        Page.Changes -> ChangesScreen(ui = ui, onBack = { page = Page.Review })
        Page.Settings -> SettingsScreen(ui = ui, onBack = { page = Page.Review }, onCopy = { copy(context, it) })
    }
}

fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Prune", text))
}
