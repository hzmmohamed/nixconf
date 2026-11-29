package nixconf.grove.ui

import android.Manifest
import android.app.StatusBarManager
import android.app.TimePickerDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.io.File
import java.io.FileOutputStream
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.grove.GroveServices
import nixconf.grove.R
import nixconf.grove.About
import nixconf.grove.Banner
import nixconf.grove.Codec
import nixconf.grove.DiaryLog
import nixconf.grove.Entry
import nixconf.grove.EntryStore
import nixconf.grove.Kind
import nixconf.grove.Listed
import nixconf.grove.Mood
import nixconf.grove.WrapUp
import nixconf.grove.NudgeSettings
import nixconf.grove.Nudges
import nixconf.grove.OpusPlayer
import nixconf.grove.RecordActivity
import nixconf.grove.RecordTile
import nixconf.grove.RecordWidget
import nixconf.grove.RecoveryKey
import nixconf.grove.State
import nixconf.grove.exportSealed
import nixconf.grove.keyBanner
import nixconf.grove.keyStatusOf
import nixconf.grove.needsUnlock
import nixconf.grove.sortKey
import nixconf.grove.totalDurationMs
import nixconf.grove.unreadableCount
import nixconf.core.DiaryField
import nixconf.core.R as CoreR
import nixconf.core.ui.EntryRow
import nixconf.core.ui.GroveSwitch
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.MetaSegment
import nixconf.core.ui.MoodSteps
import nixconf.core.ui.PaperButton
import nixconf.core.ui.QuietButton
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.applyPaperStyle
import nixconf.core.ui.paperEditTextStyle

/**
 * The diary's own home: unlock (Keystore-backed device key, biometric/device-credential),
 * the key status banner ([keyBanner], Task 6 copy), the week strip, Record/Write-instead, the
 * entry list, one entry's playback/mood/about/hide, and Settings (recovery key, hidden
 * entries, export). Its own launcher entry (manifest) - separate from [RecordActivity]
 * (capture, which never needs unlock).
 *
 * All Keystore/crypto/IO work (listing, opening an entry, (un)hiding, export) runs on
 * [Dispatchers.IO]; [GroveServices.keys] / [GroveServices.store] are the shared Task 6/7
 * instances, never re-created here. [Root] is the *only* place that shows the biometric
 * prompt (R: "exactly one prompt owner") - every screen that needs unlock asks for it through
 * a callback instead of showing its own.
 */
class DiaryActivity : ComponentActivity() {
    private lateinit var app: GroveServices

    // Read by SettingsScreen (Task 9): whether a "Notifications are off for Grove" row needs
    // showing. Never requested automatically on app start - only this button asks.
    var notifyGranted by mutableStateOf(true)
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { notifyGranted = it }

    override fun onCreate(savedInstanceState: Bundle?) {
        enablePaperEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Decrypted entries on screen: no screenshots, and Recents shows a blank card rather
        // than the last list/entry. (What is loaded is also dropped in onStop - see Root.)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        app = GroveServices.of(this)
        notifyGranted = notificationsGranted(this)
        setContent { GroveTheme { Root(app, this) } }
    }

    override fun onResume() {
        super.onResume()
        // Picks up a grant/revoke made from system Settings while this activity was paused.
        notifyGranted = notificationsGranted(this)
    }

    fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

private fun notificationsGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

// Screen navigation, encoded the same way as RecordActivity's Stage: a kind tag plus the one
// nullable string payload each variant needs, so it survives rememberSaveable across a
// configuration change without a custom Saver.
private sealed interface Screen {
    data object Home : Screen
    data class EntryDetail(val id: String) : Screen
    data object Settings : Screen
    data object Hidden : Screen
    data object Typed : Screen
}

private const val SCREEN_HOME = "home"
private const val SCREEN_ENTRY = "entry"
private const val SCREEN_SETTINGS = "settings"
private const val SCREEN_HIDDEN = "hidden"
private const val SCREEN_TYPED = "typed"

private fun Screen.encode(): Pair<String, String?> = when (this) {
    Screen.Home -> SCREEN_HOME to null
    is Screen.EntryDetail -> SCREEN_ENTRY to id
    Screen.Settings -> SCREEN_SETTINGS to null
    Screen.Hidden -> SCREEN_HIDDEN to null
    Screen.Typed -> SCREEN_TYPED to null
}

private fun decodeScreen(kind: String, payload: String?): Screen = when (kind) {
    SCREEN_ENTRY -> Screen.EntryDetail(payload!!)
    SCREEN_SETTINGS -> Screen.Settings
    SCREEN_HIDDEN -> Screen.Hidden
    SCREEN_TYPED -> Screen.Typed
    else -> Screen.Home
}

/**
 * What [loadEntries] found. Never lets an exception escape to its caller (review C: a
 * [nixconf.grove.KeyUnavailable] - e.g. the device key alias is simply missing because
 * [nixconf.grove.DeviceKeys.warmUp] hasn't finished yet - used to be rethrown straight
 * out of a `LaunchedEffect`, crashing on every open): [Locked] is "ask for unlock", [Failed]
 * is any other failure, shown as a short message with the rest of Home (Settings -> Export,
 * which needs no key) still reachable.
 */
private sealed interface HomeLoadState {
    /** Nothing loaded (yet, or any more: dropped when the activity stops). */
    data object Loading : HomeLoadState
    data class Loaded(val listed: List<Listed>) : HomeLoadState
    data class Locked(val cause: Throwable?) : HomeLoadState
    data class Failed(val cause: Throwable) : HomeLoadState
}

/**
 * [EntryStore.list], after unwrapping the private key. Never throws: every failure - whether
 * [needsUnlock] or not - becomes a [HomeLoadState], the caller never has to catch anything.
 */
private suspend fun loadEntries(app: GroveServices): HomeLoadState = withContext(Dispatchers.IO) {
    try {
        val privateKey = try {
            app.keys.privateKey()
        } catch (e: Exception) {
            return@withContext if (needsUnlock(e)) HomeLoadState.Locked(e) else HomeLoadState.Failed(e)
        }
        val listed = app.store.list(privateKey)
        val lockedCause = listed.firstOrNull { needsUnlock(it.cause) }?.cause
        if (lockedCause != null) HomeLoadState.Locked(lockedCause) else HomeLoadState.Loaded(listed)
    } catch (e: Exception) {
        HomeLoadState.Failed(e)
    }
}

/** Same shape as [HomeLoadState], for a single entry ([EntryStore.openForRead]). Never throws. */
private sealed interface EntryLoadState {
    data object Loading : EntryLoadState
    data class Loaded(val readEntry: EntryStore.ReadEntry) : EntryLoadState
    data class Locked(val cause: Throwable?) : EntryLoadState
    data class Failed(val cause: Throwable) : EntryLoadState
}

private suspend fun loadEntry(app: GroveServices, id: String): EntryLoadState = withContext(Dispatchers.IO) {
    try {
        val privateKey = try {
            app.keys.privateKey()
        } catch (e: Exception) {
            return@withContext if (needsUnlock(e)) EntryLoadState.Locked(e) else EntryLoadState.Failed(e)
        }
        try {
            EntryLoadState.Loaded(app.store.openForRead(id, privateKey))
        } catch (e: Exception) {
            if (needsUnlock(e)) EntryLoadState.Locked(e) else EntryLoadState.Failed(e)
        }
    } catch (e: Exception) {
        EntryLoadState.Failed(e)
    }
}

/**
 * Runs [block] on [Dispatchers.IO], catching every failure instead of letting it escape a
 * `scope.launch` uncaught (review #3: Hide/Unhide past the 300s auth window, typed save,
 * export). [needsUnlock] routes to [onRequestUnlock] (Root's single prompt); anything else to
 * [onFailure] (the caller's own short, fixed message - never the exception's own text).
 * [CancellationException] is rethrown, never swallowed - it's how structured concurrency
 * cancels this coroutine (e.g. the composable leaving), not an app-level failure.
 */
private suspend fun <T> diaryIo(onRequestUnlock: () -> Unit, onFailure: () -> Unit, block: suspend () -> T): T? = try {
    withContext(Dispatchers.IO) { block() }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    DiaryLog.w("diary action failed: ${e.javaClass.simpleName}")
    if (needsUnlock(e)) onRequestUnlock() else onFailure()
    null
}

/** The platform BiometricPrompt, title "Open your diary" per the brief - strong biometric or device credential. */
private fun showBiometricUnlock(activity: ComponentActivity, onSuccess: () -> Unit, onFailure: () -> Unit) {
    val prompt = BiometricPrompt.Builder(activity)
        .setTitle(activity.getString(R.string.diary_unlock_title))
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        .build()
    prompt.authenticate(
        CancellationSignal(),
        activity.mainExecutor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                DiaryLog.w("biometric unlock error $errorCode")
                onFailure()
            }
        },
    )
}

/**
 * Runs [onStop] on every ON_STOP of [lifecycle], and [onRestart] on an ON_START that follows
 * one (not the first: that's the initial load's job). Called straight from the lifecycle
 * callback, not from a recomposition - the decrypted state is gone the moment the activity
 * leaves the screen, whether or not Compose draws another frame before it comes back.
 */
@Composable
private fun OnStopAndRestart(lifecycle: Lifecycle, onStop: () -> Unit, onRestart: () -> Unit = {}) {
    val stop by rememberUpdatedState(onStop)
    val restart by rememberUpdatedState(onRestart)
    DisposableEffect(lifecycle) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    stopped = true
                    stop()
                }
                Lifecycle.Event.ON_START -> if (stopped) {
                    stopped = false
                    restart()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun Root(app: GroveServices, activity: DiaryActivity) {
    var screenKind by rememberSaveable { mutableStateOf(SCREEN_HOME) }
    var screenPayload by rememberSaveable { mutableStateOf<String?>(null) }
    val screen = decodeScreen(screenKind, screenPayload)
    fun navigate(s: Screen) {
        val (kind, payload) = s.encode()
        screenKind = kind
        screenPayload = payload
    }

    var homeState by remember { mutableStateOf<HomeLoadState>(HomeLoadState.Loading) }
    var reloadToken by remember { mutableStateOf(0) }
    // Bumped only by a Locked screen's own "Unlock" button (never auto-fired on open: R#2 -
    // a cancelled/failed prompt must leave a Locked screen with its own retry, not loop).
    var unlockAttempt by remember { mutableStateOf(0) }
    var keyLostDismissed by remember { mutableStateOf(false) }
    fun reload() {
        reloadToken++
    }
    fun requestUnlock() {
        unlockAttempt++
    }

    LaunchedEffect(reloadToken) { homeState = loadEntries(app) }

    // Leaving the screen drops every decrypted entry (the list; EntryScreen drops its own);
    // coming back reloads - silently within the key's 300 s auth window, Locked (with its
    // Unlock button) after it.
    OnStopAndRestart(activity.lifecycle, onStop = { homeState = HomeLoadState.Loading }, onRestart = { reload() })

    // The single prompt owner for the whole Activity (R#2): every screen below asks for
    // unlock through requestUnlock()/onRequestUnlock, never by showing a prompt itself.
    LaunchedEffect(unlockAttempt) {
        if (unlockAttempt == 0) return@LaunchedEffect
        showBiometricUnlock(activity, onSuccess = { reload() }, onFailure = {})
    }

    val listed = (homeState as? HomeLoadState.Loaded)?.listed.orEmpty()
    val recoverySet = app.keys.recoveryPem != null
    val causeStatus = (listed.firstNotNullOfOrNull { it.cause } ?: (homeState as? HomeLoadState.Locked)?.cause)
        ?.let { keyStatusOf(it, recoverySet) }
    val banner = keyBanner(app.keys.status(), causeStatus, keyLostDismissed)

    // Paper behind the system bars, every screen inside them; safeDrawing includes the IME, so
    // the typed entry's field and the settings' text fields stay above the keyboard.
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            when (val s = screen) {
                Screen.Home -> HomeScreen(
                    homeState = homeState,
                    banner = banner,
                    onDismissKeyLost = { app.keys.dismissKeyLost(); keyLostDismissed = true; reload() },
                    onOpenEntry = { navigate(Screen.EntryDetail(it)) },
                    onRecord = { activity.startActivity(RecordActivity.intentFor(activity, RecordActivity.SOURCE_APP)) },
                    onSettings = { navigate(Screen.Settings) },
                    onWriteInstead = { navigate(Screen.Typed) },
                    onUnlock = ::requestUnlock,
                )
                is Screen.EntryDetail -> EntryScreen(
                    app = app,
                    lifecycle = activity.lifecycle,
                    id = s.id,
                    globalReload = reloadToken,
                    onBack = { navigate(Screen.Home); reload() },
                    onRequestUnlock = ::requestUnlock,
                )
                Screen.Settings -> SettingsScreen(
                    app,
                    notifyGranted = activity.notifyGranted,
                    onRequestNotifications = activity::requestNotifications,
                    onBack = { navigate(Screen.Home) },
                    onHidden = { navigate(Screen.Hidden) },
                )
                Screen.Hidden -> HiddenScreen(
                    app,
                    listed,
                    onBack = { navigate(Screen.Settings) },
                    onReload = ::reload,
                    onRequestUnlock = ::requestUnlock,
                )
                Screen.Typed -> TypedEntryScreen(app, onDone = { navigate(Screen.Home); reload() }, onCancel = { navigate(Screen.Home) })
            }
        }
    }
    BackHandler(enabled = screen != Screen.Home) { navigate(Screen.Home) }
}

@Composable
private fun HomeScreen(
    homeState: HomeLoadState,
    banner: Banner?,
    onDismissKeyLost: () -> Unit,
    onOpenEntry: (String) -> Unit,
    onRecord: () -> Unit,
    onSettings: () -> Unit,
    onWriteInstead: () -> Unit,
    onUnlock: () -> Unit,
) {
    val visible = (homeState as? HomeLoadState.Loaded)?.listed?.mapNotNull { it.entry }?.filter { !it.hidden }.orEmpty()
    val sorted = remember(visible) { visible.sortedByDescending { it.sortKey() } }
    val zone = remember { ZoneId.systemDefault() }
    val today = remember { LocalDate.now(zone) }
    val days = remember(visible) { weekStrip(visible, today, zone) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.diary_app_title), style = MaterialTheme.typography.headlineMedium)
            // Always reachable, whatever homeState is: Settings -> Export needs no key (critical
            // review fix - Export must stay reachable even when listing itself is Locked/Failed).
            QuietButton(stringResource(R.string.diary_settings), onClick = onSettings)
        }
        if (banner != null) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(banner.message, color = MaterialTheme.colorScheme.error)
                if (banner.showDismiss) {
                    QuietButton(stringResource(R.string.diary_key_lost_dismiss), onClick = onDismissKeyLost)
                }
            }
        }
        HomeWeekStrip(days, today, Modifier.padding(vertical = 8.dp))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Record and Write-instead never need a key (capture is key-independent, Task 7) -
            // kept reachable whatever homeState is, same reasoning as Settings above.
            InkButton(stringResource(R.string.diary_record_button), onClick = onRecord, modifier = Modifier.fillMaxWidth(), icon = CoreR.drawable.ic_mic, large = true)
            PaperButton(
                stringResource(R.string.diary_write_instead),
                onClick = onWriteInstead,
                modifier = Modifier.fillMaxWidth(),
                icon = CoreR.drawable.ic_edit,
                large = true,
            )
        }
        when (homeState) {
            HomeLoadState.Loading -> CircularProgressIndicator(Modifier.padding(16.dp))
            is HomeLoadState.Locked -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.diary_locked_message))
                InkButton(stringResource(R.string.diary_unlock_button), onClick = onUnlock)
            }
            is HomeLoadState.Failed -> Text(
                stringResource(R.string.diary_load_failed),
                Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.error,
            )
            is HomeLoadState.Loaded -> {
                // R28: an unreadable entry used to just vanish off the list with nothing to
                // show for it. unreadableCount is pure (EntryStore.kt) - never counts a
                // readable entry, hidden or not, since there's no way to know a decoded
                // entry's hidden flag without decoding it (which is exactly what failed here).
                val unreadable = unreadableCount(homeState.listed)
                if (unreadable > 0) {
                    Text(
                        pluralStringResource(R.plurals.diary_unreadable_entries, unreadable, unreadable),
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (sorted.isEmpty()) {
                    FirstRun(Modifier.padding(top = 32.dp))
                } else {
                    LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
                        items(sorted, key = { it.id }) { entry -> EntryListRow(entry, today, onClick = { onOpenEntry(entry.id) }) }
                    }
                }
            }
        }
    }
}

/**
 * Home with no entries yet (first run): where else recording starts, with the system's own
 * "add" prompts for the Quick Settings tile (API 33+) and the widget (when the launcher can
 * pin one). These asks live here, not on the record screen, which only ever asks for the
 * microphone. Phase 4 redraws Home around it.
 */
@Composable
private fun FirstRun(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val tileLabel = stringResource(R.string.diary_tile_label)
    val widgets = remember { AppWidgetManager.getInstance(context).takeIf { it.isRequestPinAppWidgetSupported } }
    StatusBlock(
        icon = CoreR.drawable.ic_mic,
        title = stringResource(R.string.diary_empty_title),
        body = stringResource(R.string.diary_empty_body),
        modifier = modifier,
    ) {
        if (Build.VERSION.SDK_INT >= 33) {
            PaperButton(stringResource(R.string.diary_add_tile), icon = CoreR.drawable.ic_add, onClick = {
                context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(context, RecordTile::class.java),
                    tileLabel,
                    Icon.createWithResource(context, CoreR.drawable.ic_mic),
                    context.mainExecutor,
                ) { }
            })
        }
        if (widgets != null) {
            QuietButton(stringResource(R.string.diary_add_widget), onClick = {
                widgets.requestPinAppWidget(ComponentName(context, RecordWidget::class.java), null, null)
            })
        }
    }
}

/**
 * One entry in Home's list, drawn by :core's [EntryRow]: date and time, then the duration or
 * "Interrupted" (an interrupted entry was never finished, so it has no total; typed entries
 * show none) and the mood words, the mood mark at the end.
 */
@Composable
private fun EntryListRow(entry: Entry, today: LocalDate, onClick: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val at = Instant.ofEpochMilli(entry.recordedAt).atZone(ZoneId.of(entry.zone))
    val time = GroveFormat.shortDate(at.toLocalDate(), today, locale) + " · " +
        GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(context), locale)
    val total = entry.totalDurationMs()
    val interrupted = stringResource(R.string.diary_entry_interrupted)
    val meta = buildList {
        if (total != null) add(MetaSegment(GroveFormat.duration(total)))
        if (entry.state == State.Interrupted) add(MetaSegment(interrupted, warning = true))
        entry.mood?.words?.takeIf { it.isNotEmpty() }?.let { add(MetaSegment(it.joinToString(", "))) }
    }
    val scale = entry.mood?.scale
    EntryRow(
        icon = if (entry.kind == Kind.typed) CoreR.drawable.ic_edit else CoreR.drawable.ic_mic,
        time = time,
        meta = meta,
        excerpt = null,
        mood = scale,
        onClick = onClick,
        iconDescription = kindLabel(entry.kind),
        moodDescription = scale?.let { stringResource(R.string.diary_mood_of, it, MoodSteps.MAX) }
            ?: stringResource(R.string.diary_entry_no_mood),
    )
}

@Composable
private fun kindLabel(kind: Kind): String = when (kind) {
    Kind.spoken -> stringResource(R.string.diary_kind_spoken)
    Kind.typed -> stringResource(R.string.diary_kind_typed)
}

@Composable
private fun EntryStatusScreen(onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        QuietButton(stringResource(R.string.diary_back), onClick = onBack)
        content()
    }
}

@Composable
private fun EntryScreen(
    app: GroveServices,
    lifecycle: Lifecycle,
    id: String,
    globalReload: Int,
    onBack: () -> Unit,
    onRequestUnlock: () -> Unit,
) {
    var loadState by remember { mutableStateOf<EntryLoadState>(EntryLoadState.Loading) }
    var readEntry by remember { mutableStateOf<EntryStore.ReadEntry?>(null) }
    // Kept separate from readEntry.entry so a mood/about edit (readEntry.update, which needs
    // only public keys and never touches the audio file) can update what's shown without ever
    // re-running loadEntry or recreating the OpusPlayer below (review #6) - that would otherwise
    // reopen the audio file and restart playback from scratch on every edit mid-listen.
    var entrySnapshot by remember { mutableStateOf<Entry?>(null) }
    var player by remember { mutableStateOf<OpusPlayer?>(null) }
    var actionFailed by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(id, globalReload) {
        val result = loadEntry(app, id)
        loadState = result
        if (result is EntryLoadState.Loaded) {
            player?.release()
            readEntry = result.readEntry
            entrySnapshot = result.readEntry.entry
            player = OpusPlayer(result.readEntry)
        }
    }

    DisposableEffect(Unit) {
        onDispose { player?.release() } // signals the decode thread; never joins (review #6)
    }

    // Leaving the screen drops the decrypted entry and its player; Root's reload on the way
    // back (globalReload) loads it again.
    OnStopAndRestart(lifecycle, onStop = {
        player?.release()
        player = null
        readEntry = null
        entrySnapshot = null
        loadState = EntryLoadState.Loading
    })

    when (loadState) {
        EntryLoadState.Loading -> {
            EntryStatusScreen(onBack) { CircularProgressIndicator() }
            return
        }
        is EntryLoadState.Locked -> {
            EntryStatusScreen(onBack) {
                Text(stringResource(R.string.diary_locked_message))
                InkButton(stringResource(R.string.diary_unlock_button), onClick = onRequestUnlock)
            }
            return
        }
        is EntryLoadState.Failed -> {
            EntryStatusScreen(onBack) {
                Text(stringResource(R.string.diary_load_failed), color = MaterialTheme.colorScheme.error)
            }
            return
        }
        is EntryLoadState.Loaded -> Unit // fall through below
    }
    val entry = entrySnapshot ?: return

    val playingFlow = remember(player) { player?.playing ?: MutableStateFlow(false) }
    val isPlaying by playingFlow.collectAsState()
    val positionFlow = remember(player) { player?.positionMs ?: MutableStateFlow(0L) }
    val positionMs by positionFlow.collectAsState()

    // OpusPlayer.error (review #1): useAudioFrames only unwraps the entry key lazily, at Play
    // time - a Play tapped after the 300s auth window dies on the decode thread with nothing
    // visible until this is observed. needsUnlock -> ask for unlock (a fresh OpusPlayer gets
    // created once the reload after a successful unlock re-fetches this entry, so Play works
    // again); anything else -> a short, fixed message.
    val errorFlow = remember(player) { player?.error ?: MutableStateFlow<Throwable?>(null) }
    val playbackError by errorFlow.collectAsState()
    val playFailedMessage = stringResource(R.string.diary_play_failed)
    LaunchedEffect(playbackError) {
        val err = playbackError ?: return@LaunchedEffect
        if (needsUnlock(err)) onRequestUnlock() else actionFailed = playFailedMessage
    }

    fun applyUpdate(onFailMessage: String, f: (Entry) -> Entry) {
        scope.launch {
            val updated = diaryIo(onRequestUnlock, { actionFailed = onFailMessage }) {
                readEntry?.update(f)
                readEntry?.entry
            }
            if (updated != null) entrySnapshot = updated
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        QuietButton(stringResource(R.string.diary_back), onClick = onBack)
        Text(formatEntryDate(entry), style = MaterialTheme.typography.titleLarge)
        if (entry.state == State.Interrupted) {
            Text(stringResource(R.string.diary_entry_interrupted), color = MaterialTheme.colorScheme.error)
        }
        actionFailed?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        if (entry.codec != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InkButton(if (isPlaying) stringResource(R.string.diary_entry_pause) else stringResource(R.string.diary_entry_play), onClick = {
                    val p = player ?: return@InkButton
                    if (isPlaying) p.pause() else p.play()
                })
                // No total for an entry that was never finished ("Interrupted" shows above).
                val total = entry.totalDurationMs()
                Text(if (total != null) "${GroveFormat.duration(positionMs)} / ${GroveFormat.duration(total)}" else GroveFormat.duration(positionMs))
            }
        } else {
            entry.text?.let { Text(it) }
        }

        val updateFailedMessage = stringResource(R.string.diary_update_failed)
        MoodSection(app, entry, onSave = { mood -> applyUpdate(updateFailedMessage) { it.copy(mood = mood) } })

        Text(stringResource(R.string.diary_entry_about), style = MaterialTheme.typography.titleSmall)
        Text(aboutLabel(entry.about))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietButton(stringResource(R.string.diary_about_now), onClick = { applyUpdate(updateFailedMessage) { it.copy(about = null) } })
            QuietButton(stringResource(R.string.diary_about_today), onClick = {
                applyUpdate(updateFailedMessage) { it.copy(about = About.Day(LocalDate.now().toString())) }
            })
            QuietButton(stringResource(R.string.diary_about_yesterday), onClick = {
                applyUpdate(updateFailedMessage) { it.copy(about = About.Day(LocalDate.now().minusDays(1).toString())) }
            })
        }

        val hideFailedMessage = stringResource(R.string.diary_hide_failed)
        PaperButton(stringResource(R.string.diary_hide), onClick = {
            scope.launch {
                val ok = diaryIo(onRequestUnlock, { actionFailed = hideFailedMessage }) {
                    app.store.setHidden(id, true, app.keys.privateKey())
                }
                if (ok != null) onBack()
            }
        })
    }
}

@Composable
private fun MoodSection(app: GroveServices, entry: Entry, onSave: (Mood?) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        // Phase 4 turns this into the inline wrap-up card; until then the same mood parts.
        val words by app.moodWords.words.collectAsState()
        var choice by remember(entry.id) { mutableStateOf(WrapUp(scale = entry.mood?.scale, words = entry.mood?.words.orEmpty())) }
        MoodAndWords(choice, words, onChange = { choice = it }, onAddWord = app.moodWords::add)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietButton(stringResource(R.string.diary_cancel), onClick = { editing = false })
            InkButton(stringResource(R.string.diary_mood_save), onClick = {
                onSave(choice.mood())
                editing = false
            })
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val words = entry.mood?.words.orEmpty().joinToString()
            val scale = entry.mood?.scale
            val summary = when {
                scale != null && words.isNotEmpty() -> stringResource(R.string.diary_mood_summary_scale_words, scale, words)
                scale != null -> stringResource(R.string.diary_mood_summary_scale, scale)
                words.isNotEmpty() -> words
                else -> stringResource(R.string.diary_entry_no_mood)
            }
            Text(summary)
            QuietButton(stringResource(R.string.diary_entry_edit_mood), onClick = { editing = true })
        }
    }
}

@Composable
private fun SettingsScreen(
    app: GroveServices,
    notifyGranted: Boolean,
    onRequestNotifications: () -> Unit,
    onBack: () -> Unit,
    onHidden: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pemInput by remember { mutableStateOf("") }
    var recoveryError by remember { mutableStateOf<String?>(null) }
    var recoveryFingerprint by remember {
        mutableStateOf(currentRecoveryFingerprint(app))
    }
    var exportStatus by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        QuietButton(stringResource(R.string.diary_back), onClick = onBack)
        Text(stringResource(R.string.diary_settings), style = MaterialTheme.typography.titleLarge)

        Text(stringResource(R.string.diary_recovery_key_title), style = MaterialTheme.typography.titleMedium)
        val fp = recoveryFingerprint
        if (fp != null) {
            Text(stringResource(R.string.diary_recovery_key_fingerprint, fp))
            PaperButton(stringResource(R.string.diary_recovery_key_remove), onClick = {
                app.keys.recoveryPem = null
                recoveryFingerprint = null
            })
        } else {
            OutlinedTextField(
                value = pemInput,
                onValueChange = { pemInput = it; recoveryError = null },
                label = { Text(stringResource(R.string.diary_recovery_key_paste_label)) },
                modifier = Modifier.fillMaxWidth(),
            )
            recoveryError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            InkButton(stringResource(R.string.diary_recovery_key_save), onClick = {
                try {
                    app.keys.recoveryPem = pemInput
                    recoveryFingerprint = currentRecoveryFingerprint(app)
                    pemInput = ""
                } catch (e: IllegalArgumentException) {
                    recoveryError = e.message
                }
            })
        }

        if (!notifyGranted) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.diary_notifications_off), color = MaterialTheme.colorScheme.error)
                QuietButton(stringResource(R.string.diary_notifications_enable), onClick = onRequestNotifications)
            }
        }

        NudgeSettingsSection(context, scope)

        PaperButton(stringResource(R.string.diary_hidden_entries), onClick = onHidden, modifier = Modifier.fillMaxWidth())

        val exportFailedMessage = stringResource(R.string.diary_export_failed)
        InkButton(stringResource(R.string.diary_export), onClick = {
            scope.launch {
                exportStatus = context.getString(R.string.diary_exporting)
                val uri = diaryIo(onRequestUnlock = {}, onFailure = { exportStatus = exportFailedMessage }) {
                    exportAndWriteZip(context)
                }
                if (uri != null) {
                    exportStatus = null
                    shareExport(context, uri)
                }
            }
        }, modifier = Modifier.fillMaxWidth())
        exportStatus?.let { Text(it) }
    }
}

/**
 * Daily reminder (switch + time) and weekly review (switch + day + time) rows. Each change
 * is saved and re-armed immediately ([Nudges.save]) - there's no separate "Apply" step.
 */
@Composable
private fun NudgeSettingsSection(context: Context, scope: CoroutineScope) {
    var settings by remember { mutableStateOf(Nudges.settings(context)) }
    fun update(f: (NudgeSettings) -> NudgeSettings) {
        val next = f(settings)
        settings = next
        scope.launch(Dispatchers.IO) { Nudges.save(context, next) }
    }

    Text(stringResource(R.string.diary_nudge_daily_title), style = MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.diary_nudge_daily_row, settings.dailyAt.toString()))
        GroveSwitch(checked = settings.dailyOn, onCheckedChange = { on -> update { it.copy(dailyOn = on) } })
    }
    PaperButton(stringResource(R.string.diary_nudge_change_time), onClick = { pickTime(context, settings.dailyAt) { t -> update { it.copy(dailyAt = t) } } })

    Text(stringResource(R.string.diary_nudge_weekly_title), style = MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.diary_nudge_weekly_row, settings.weeklyDay.name, settings.weeklyAt.toString()))
        GroveSwitch(checked = settings.weeklyOn, onCheckedChange = { on -> update { it.copy(weeklyOn = on) } })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PaperButton(stringResource(R.string.diary_nudge_change_time), onClick = { pickTime(context, settings.weeklyAt) { t -> update { it.copy(weeklyAt = t) } } })
        var dayMenuOpen by remember { mutableStateOf(false) }
        Box {
            PaperButton(settings.weeklyDay.name, onClick = { dayMenuOpen = true })
            DropdownMenu(expanded = dayMenuOpen, onDismissRequest = { dayMenuOpen = false }) {
                DayOfWeek.values().forEach { day ->
                    DropdownMenuItem(
                        text = { Text(day.name) },
                        onClick = { update { it.copy(weeklyDay = day) }; dayMenuOpen = false },
                    )
                }
            }
        }
    }
}

private fun pickTime(context: Context, current: LocalTime, onPicked: (LocalTime) -> Unit) {
    TimePickerDialog(context, { _, hour, minute -> onPicked(LocalTime.of(hour, minute)) }, current.hour, current.minute, true).show()
}

private fun currentRecoveryFingerprint(app: GroveServices): String? =
    app.keys.recoveryPem?.let { pem -> RecoveryKey.parsePem(pem).getOrNull()?.let(RecoveryKey::fingerprint) }

private val EXPORT_FILE_STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")

// Writes a fresh export zip to cacheDir/export, deleting any older ones first (one export at
// a time is all the share sheet needs) - never anything but ciphertext, see exportSealed.
// Needs no private key (review C: Export must stay reachable with the diary locked).
private fun exportAndWriteZip(context: Context): Uri {
    val dir = File(context.cacheDir, "export")
    dir.mkdirs()
    dir.listFiles()?.forEach { it.delete() }
    val name = "diary-export-${EXPORT_FILE_STAMP.format(LocalDateTime.now())}.zip"
    val file = File(dir, name)
    val diaryRoot = File(context.filesDir, "diary")
    FileOutputStream(file).use { out -> exportSealed(diaryRoot, out) }
    return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
}

private fun shareExport(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/zip")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, context.getString(R.string.diary_export_share_title)))
}

@Composable
private fun HiddenScreen(
    app: GroveServices,
    listed: List<Listed>,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onRequestUnlock: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val hidden = remember(listed) { listed.mapNotNull { it.entry }.filter { it.hidden }.sortedByDescending { it.sortKey() } }
    var actionFailed by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        QuietButton(stringResource(R.string.diary_back), onClick = onBack)
        Text(stringResource(R.string.diary_hidden_entries), style = MaterialTheme.typography.titleLarge)
        actionFailed?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (hidden.isEmpty()) {
            Text(stringResource(R.string.diary_no_hidden_entries), Modifier.padding(top = 8.dp))
        } else {
            val unhideFailedMessage = stringResource(R.string.diary_unhide_failed)
            LazyColumn {
                items(hidden, key = { it.id }) { entry ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(formatEntryDate(entry))
                        QuietButton(stringResource(R.string.diary_unhide), onClick = {
                            scope.launch {
                                val ok = diaryIo(onRequestUnlock, { actionFailed = unhideFailedMessage }) {
                                    app.store.setHidden(entry.id, false, app.keys.privateKey())
                                }
                                if (ok != null) onReload()
                            }
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun TypedEntryScreen(app: GroveServices, onDone: () -> Unit, onCancel: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.diary_write_instead), style = MaterialTheme.typography.titleLarge)
        DiaryTextField(onTextChange = { text = it }, modifier = Modifier.fillMaxWidth())
        if (saveFailed) Text(stringResource(R.string.diary_typed_save_failed), color = MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InkButton(
                stringResource(R.string.diary_save),
                enabled = text.isNotBlank() && !saving,
                onClick = {
                    saving = true
                    saveFailed = false
                    val toSave = text
                    scope.launch {
                        // Typed entries need no private key at all (create/update/finish are all
                        // public-key operations) - diaryIo's needsUnlock branch realistically
                        // never fires here, but routes through the same helper for consistency.
                        val done = diaryIo(onRequestUnlock = {}, onFailure = { saveFailed = true }) {
                            // create() needs a non-null Codec; a typed entry has no audio, so the
                            // codec is cleared right back out before finish(). active = false:
                            // this must never steal EntryStore.activeId from a real recording
                            // that might be in progress at the same time (review fix).
                            val open = app.store.create(Kind.typed, Codec.pcm_s16le, ZoneId.systemDefault().id, active = false)
                            open.update { it.copy(codec = null, text = toSave) }
                            open.finish(0)
                        }
                        saving = false
                        if (done != null) {
                            app.entriesChanged()
                            onDone()
                        }
                    }
                },
            )
            QuietButton(stringResource(R.string.diary_cancel), onClick = onCancel)
        }
    }
}

/**
 * The typed entry's field: a platform EditText, since Compose's text fields can't set
 * [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING]. That flag is what keeps the entry out of
 * keyboards' learning (Gboard and the like). That flag plus [DiaryField.NO_DICTATION] in
 * privateImeOptions, in one of [DiaryField.PACKAGES], is what makes Pollen's keyboard refuse
 * dictation here (Pollen's ime/Fields.kt, diaryFieldDisablesDrafts): dictating would write a
 * plaintext WAV draft to Pollen's files/drafts and send the audio to the server. Record a
 * voice entry instead.
 */
@Composable
private fun DiaryTextField(onTextChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val onChange by rememberUpdatedState(onTextChange)
    val style = paperEditTextStyle()
    AndroidView(
        factory = { context ->
            EditText(context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                privateImeOptions = DiaryField.NO_DICTATION
                hint = context.getString(R.string.diary_typed_placeholder)
                minLines = 4
                gravity = Gravity.TOP or Gravity.START
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) = onChange(s?.toString().orEmpty())
                })
            }
        },
        update = { field -> field.applyPaperStyle(style) },
        modifier = modifier,
    )
}

@Composable
private fun aboutLabel(about: About?): String = when (about) {
    null -> stringResource(R.string.diary_about_label_now)
    is About.Day -> stringResource(R.string.diary_about_label_day, about.date)
    is About.Range -> stringResource(R.string.diary_about_label_range, about.from, about.to)
}

private val ENTRY_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM")

private fun formatEntryDate(entry: Entry): String =
    Instant.ofEpochMilli(entry.recordedAt).atZone(ZoneId.of(entry.zone)).toLocalDate().format(ENTRY_DATE_FORMAT)
