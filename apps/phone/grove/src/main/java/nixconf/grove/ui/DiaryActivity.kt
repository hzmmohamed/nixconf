package nixconf.grove.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.NavIcon
import nixconf.core.ui.Screen
import nixconf.core.ui.TopBar
import nixconf.core.ui.showPaper
import nixconf.grove.DiaryLog
import nixconf.grove.EntryStore
import nixconf.grove.GroveServices
import nixconf.grove.Listed
import nixconf.grove.Nudges
import nixconf.grove.R
import nixconf.grove.RecState
import nixconf.grove.RecordActivity
import nixconf.grove.keyBanner
import nixconf.grove.keyStatusOf
import nixconf.grove.needsUnlock

/**
 * The diary's own home: unlock (Keystore-backed device key, biometric/device-credential),
 * and a small back stack of pages ([PageStack]): Home (HomeScreen.kt), one entry
 * (EntryScreen.kt), Write (WriteScreen.kt), From paper (PaperFlow.kt), and Settings (SettingsScreen.kt) with its
 * sub-pages Recovery key, Mood words, Hidden entries and Sync. Its own
 * launcher entry (manifest) - separate from [RecordActivity] (capture, which never needs
 * unlock).
 *
 * All Keystore/crypto/IO work (listing, opening an entry, (un)hiding, export) runs on
 * [Dispatchers.IO]; [GroveServices.keys] / [GroveServices.store] are the shared Task 6/7
 * instances, never re-created here. [Root] is the *only* place that shows the biometric
 * prompt (R: "exactly one prompt owner") - every screen that needs unlock asks for it through
 * a callback instead of showing its own.
 */
class DiaryActivity : ComponentActivity() {
    private lateinit var app: GroveServices

    /** A page an intent asked for ([EXTRA_OPEN]), until [Root] opens it (once). */
    private val openRequest = MutableStateFlow<String?>(null)

    // Read by SettingsScreen: whether the "Notifications are off" banner shows. Never asked
    // for on app start - only its "Turn on" asks.
    var notificationsOn by mutableStateOf(true)
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsOn = notificationsEnabled(this)
        // Denied for good (the system answered without asking): the app's notification
        // settings are the only place left to turn them on. A plain "Don't allow" stays put.
        if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) openNotificationSettings()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enablePaperEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Decrypted entries on screen: no screenshots, and Recents shows a blank card rather
        // than the last list/entry. (What is loaded is also dropped in onStop - see Root.)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        app = GroveServices.of(this)
        notificationsOn = notificationsEnabled(this)
        // A recreation keeps its own stack: the intent that opened it was already handled.
        if (savedInstanceState == null) openRequest.value = openRequestOf(intent.getStringExtra(EXTRA_OPEN), intent.flags)
        setContent { GroveTheme { Root(app, this, openRequest) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openRequestOf(intent.getStringExtra(EXTRA_OPEN), intent.flags)?.let { openRequest.value = it }
    }

    override fun onResume() {
        super.onResume()
        // Picks up a grant/revoke made from system Settings while this activity was paused.
        notificationsOn = notificationsEnabled(this)
    }

    /** Settings' "Turn on": the permission prompt while it can still show, else the system's page. */
    fun turnOnNotifications() {
        val ungranted = Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (ungranted) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) else openNotificationSettings()
    }

    private fun openNotificationSettings() {
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    companion object {
        /** A page to open over Home: [OPEN_REVIEW] (the weekly nudge's tap). */
        const val EXTRA_OPEN = "open"
        const val OPEN_REVIEW = "review"
    }
}

/** The permission (API 33+) and the app-wide switch in system settings: either off means no reminders. */
private fun notificationsEnabled(context: Context): Boolean =
    context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

/**
 * What [loadEntries] found. Never lets an exception escape to its caller (review C: a
 * [nixconf.grove.KeyUnavailable] - e.g. the device key alias is simply missing because
 * [nixconf.grove.DeviceKeys.warmUp] hasn't finished yet - used to be rethrown straight
 * out of a `LaunchedEffect`, crashing on every open): [Locked] is "ask for unlock", [Failed]
 * is any other failure, shown as a short message with the rest of Home (Settings -> Export,
 * which needs no key) still reachable.
 */
internal sealed interface HomeLoadState {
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
internal suspend fun loadEntries(app: GroveServices): HomeLoadState = withContext(Dispatchers.IO) {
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
internal sealed interface EntryLoadState {
    data object Loading : EntryLoadState
    data class Loaded(val readEntry: EntryStore.ReadEntry) : EntryLoadState
    data class Locked(val cause: Throwable?) : EntryLoadState
    data class Failed(val cause: Throwable) : EntryLoadState
}

internal suspend fun loadEntry(app: GroveServices, id: String): EntryLoadState = withContext(Dispatchers.IO) {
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
internal suspend fun <T> diaryIo(onRequestUnlock: () -> Unit, onFailure: () -> Unit, block: suspend () -> T): T? = try {
    withContext(Dispatchers.IO) { block() }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    DiaryLog.w("diary action failed: ${e.javaClass.simpleName}")
    if (needsUnlock(e)) onRequestUnlock() else onFailure()
    null
}

/**
 * The platform BiometricPrompt, title "Open your diary" per the brief - strong biometric or
 * device credential. The record screen's paused entry asks through it too ([title],
 * [subtitle]: "Unlock Grove", "To resume your paused entry").
 */
internal fun showBiometricUnlock(
    activity: ComponentActivity,
    onSuccess: () -> Unit,
    onFailure: () -> Unit,
    title: String = activity.getString(R.string.diary_unlock_title),
    subtitle: String? = null,
) {
    val builder = BiometricPrompt.Builder(activity)
        .setTitle(title)
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
    if (subtitle != null) builder.setSubtitle(subtitle)
    val prompt = builder.build()
    // A prompt that can't be shown (a missing permission, no screen lock set) is a failed
    // unlock, never a crash: the Locked screen stays and its Unlock can be tried again.
    try {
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
    } catch (e: RuntimeException) {
        DiaryLog.w("biometric unlock could not start: ${e.javaClass.simpleName}")
        onFailure()
    }
}

/**
 * Runs [onStop] on every ON_STOP of [lifecycle], and [onRestart] on an ON_START that follows
 * one (not the first: that's the initial load's job). Called straight from the lifecycle
 * callback, not from a recomposition - the decrypted state is gone the moment the activity
 * leaves the screen, whether or not Compose draws another frame before it comes back.
 */
@Composable
internal fun OnStopAndRestart(lifecycle: Lifecycle, onStop: () -> Unit, onRestart: () -> Unit = {}) {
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

private val PageStackSaver = listSaver<List<Page>, String>(save = { PageStack.encode(it) }, restore = { PageStack.decode(it) })

/** Material's fade-through at [ms] (Motion.base; 0 with animations off): out first, then in. */
private fun fadeThrough(ms: Int): ContentTransform =
    fadeIn(tween(ms * 65 / 100, delayMillis = ms * 35 / 100)) togetherWith fadeOut(tween(ms * 35 / 100))

/**
 * The page an intent's [DiaryActivity.EXTRA_OPEN] asks for. Reopened from Recents, the intent
 * is the one that first started the task (the nudge's tap): it asks for nothing again.
 */
internal fun openRequestOf(extra: String?, flags: Int): String? =
    extra.takeIf { (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0 }

@Composable
private fun Root(app: GroveServices, activity: DiaryActivity, openRequest: MutableStateFlow<String?>) {
    // The back stack (PageStack): every screen pushes what it opens, system Back and each
    // screen's back/close pop one level, down to Home. Each page keeps its own saved state
    // (scroll, drafts) while it is on the stack, and drops it when popped.
    var stack by rememberSaveable(stateSaver = PageStackSaver) { mutableStateOf(PageStack.initial) }
    val pages = rememberSaveableStateHolder()

    var homeState by remember { mutableStateOf<HomeLoadState>(HomeLoadState.Loading) }
    var reloadToken by remember { mutableStateOf(0) }
    // Bumped only by a Locked screen's own "Unlock" button (never auto-fired on open: R#2 -
    // a cancelled/failed prompt must leave a Locked screen with its own retry, not loop).
    var unlockAttempt by remember { mutableStateOf(0) }
    var keyLostDismissed by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Search's query, filters and hits, above its page so Back from a hit's entry finds them.
    val search = remember { SearchSession() }
    fun reload() {
        reloadToken++
    }
    fun requestUnlock() {
        unlockAttempt++
    }
    fun open(page: Page) {
        stack = PageStack.push(stack, page)
    }
    fun back() {
        val next = PageStack.pop(stack)
        if (next == stack) return
        // Leaving Search drops what it found (decrypted), so it opens afresh next time.
        if (stack.last() == Page.Search) search.clear()
        pages.removeState(stack.last().encode())
        stack = next
        // What was changed up there (a mood, a new typed entry) shows on the way back.
        if (next.last() == Page.Home) reload()
    }

    // The weekly nudge's tap: the Review of the current week, on top of whatever is open (a
    // draft under it is kept), and the notification goes.
    val requested by openRequest.collectAsState()
    LaunchedEffect(requested) {
        if (requested == DiaryActivity.OPEN_REVIEW) {
            Nudges.cancelNotification(activity, Nudges.KIND_WEEKLY)
            open(Page.Review())
        }
        if (requested != null) openRequest.value = null
    }
    // The arrows in the Review: the same page, another week.
    fun showWeek(week: LocalDate?) {
        val top = stack.last()
        if (top !is Page.Review || top.week == week) return
        pages.removeState(top.encode())
        stack = stack.dropLast(1) + Page.Review(week)
    }

    // Registered before any page's own handler, so Write (discard first) and an open Edit
    // card (Done first) get Back before this does.
    BackHandler(enabled = stack.size > 1) { back() }

    LaunchedEffect(reloadToken) { homeState = loadEntries(app) }

    // Unlocked (the list opened): entries sealed before pairing get the brain recipient now,
    // while the device key's unlock window is open (protocol §5.1). Quiet, in the background.
    LaunchedEffect(homeState) {
        if (homeState is HomeLoadState.Loaded) {
            withContext(Dispatchers.IO) {
                try {
                    app.sync.backfill(app.keys.privateKey())
                } catch (e: Exception) {
                    DiaryLog.w("backfill skipped: ${e.javaClass.simpleName}")
                }
            }
        }
    }
    val syncView by app.sync.view.collectAsState()
    // The paused entry's row on Home (A): from the recording itself, so it shows locked too.
    val recState by app.recording.state.collectAsState()

    // Leaving the screen drops every decrypted entry (the list; EntryScreen drops its own);
    // coming back reloads - silently within the key's 300 s auth window, Locked (with its
    // Unlock button) after it.
    OnStopAndRestart(activity.lifecycle, onStop = {
        homeState = HomeLoadState.Loading
        search.clear()
    }, onRestart = { reload() })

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
    // Home's way into the Review: a banner inside the weekly nudge's window (the setting is read
    // again with each reload, so a changed day shows on the way back from Settings).
    val today = LocalDate.now()
    var weeklyDay by remember { mutableStateOf<DayOfWeek?>(null) }
    LaunchedEffect(homeState, reloadToken) { weeklyDay = withContext(Dispatchers.IO) { Nudges.settings(activity).weeklyDay } }
    val pausedId = (recState as? RecState.Paused)?.entryId
    val reviewBanner = remember(listed, pausedId, today, weeklyDay) {
        weeklyDay?.let { day -> reviewBanner(listed.mapNotNull { it.entry }.filter { it.id != pausedId }, today, day) }
    }

    // Hide (Entry's overflow) goes back to Home and offers Undo there for the snackbar's 5 s.
    val hiddenMessage = stringResource(R.string.diary_entry_hidden)
    val undoLabel = stringResource(R.string.diary_undo)
    val unhideFailedMessage = stringResource(R.string.diary_unhide_failed)
    fun entryHidden(id: String) {
        back()
        scope.launch {
            if (snackbar.showPaper(hiddenMessage, undoLabel) != SnackbarResult.ActionPerformed) return@launch
            val undone = diaryIo(::requestUnlock, { scope.launch { snackbar.showPaper(unhideFailedMessage) } }) {
                app.store.setHidden(id, false, app.keys.privateKey())
            }
            if (undone != null) reload()
        }
    }

    val motion = GroveTheme.motion
    AnimatedContent(
        targetState = stack.last(),
        transitionSpec = { fadeThrough(motion.base) },
        contentKey = { it.encode() },
        label = "page",
    ) { page ->
        pages.SaveableStateProvider(page.encode()) {
            when (page) {
                Page.Home -> HomeScreen(
                    app = app,
                    lifecycle = activity.lifecycle,
                    homeState = homeState,
                    banner = banner,
                    snackbar = snackbar,
                    onDismissKeyLost = { app.keys.dismissKeyLost(); keyLostDismissed = true; reload() },
                    onOpenEntry = { open(Page.Entry(it)) },
                    onRecord = { activity.startActivity(RecordActivity.intentFor(activity, RecordActivity.SOURCE_APP)) },
                    onWrite = { open(Page.Write()) },
                    onPaper = { open(Page.Paper) },
                    onSettings = { open(Page.Settings) },
                    onUnlock = ::requestUnlock,
                    syncWaiting = SyncText.homeGlyph(syncView),
                    onSync = { open(Page.Sync) },
                    paused = (recState as? RecState.Paused)?.let {
                        PausedHome(it.entryId, it.durationMs, app.recording.pausedNeedsKey(), app.recording.pausedAt)
                    },
                    onResumePaused = { activity.startActivity(RecordActivity.resumePausedIntent(activity)) },
                    reviewBanner = reviewBanner,
                    onReview = { open(Page.Review()) },
                    onSearch = { open(Page.Search) },
                )
                is Page.Entry -> EntryScreen(
                    app = app,
                    lifecycle = activity.lifecycle,
                    id = page.id,
                    globalReload = reloadToken,
                    onBack = ::back,
                    onHidden = { entryHidden(page.id) },
                    onRequestUnlock = ::requestUnlock,
                    atMs = page.atMs,
                )
                // The once-only Do Not Disturb ask comes before the first capture of any kind.
                is Page.Write -> QuietAccessGate(app.quiet) { WriteScreen(app, activity.lifecycle, about = page.about, onLeave = ::back) }
                Page.Settings -> SettingsScreen(
                    app,
                    listed = (homeState as? HomeLoadState.Loaded)?.listed,
                    notificationsOn = activity.notificationsOn,
                    onTurnOnNotifications = activity::turnOnNotifications,
                    onBack = ::back,
                    onOpen = ::open,
                )
                Page.Hidden -> HiddenScreen(
                    app,
                    homeState,
                    onBack = ::back,
                    onReload = ::reload,
                    onRequestUnlock = ::requestUnlock,
                )
                Page.RecoveryKey -> RecoveryKeyScreen(app, onBack = ::back)
                Page.MoodWords -> MoodWordsScreen(app, onBack = ::back)
                Page.Sync -> SyncScreen(app, onBack = ::back)
                Page.Paper -> QuietAccessGate(app.quiet) { PaperFlowScreen(app, onLeave = ::back, onRequestUnlock = ::requestUnlock) }
                is Page.Review -> ReviewScreen(
                    app = app,
                    lifecycle = activity.lifecycle,
                    globalReload = reloadToken,
                    week = page.week,
                    onWeek = ::showWeek,
                    onClose = ::back,
                    onWrite = { open(Page.Write(it)) },
                    onOpenEntry = { id, atMs -> open(Page.Entry(id, atMs)) },
                    onRequestUnlock = ::requestUnlock,
                )
                Page.Search -> SearchScreen(
                    app = app,
                    session = search,
                    lifecycle = activity.lifecycle,
                    globalReload = reloadToken,
                    onBack = ::back,
                    onOpenEntry = { id, atMs -> open(Page.Entry(id, atMs)) },
                    onSync = { open(Page.Sync) },
                    onRequestUnlock = ::requestUnlock,
                )
            }
        }
    }
}

/** A page that couldn't show its content: back in the top bar, [content] (a StatusBlock) centred. */
@Composable
internal fun StatusPage(onBack: () -> Unit, title: String = "", content: @Composable () -> Unit) {
    Screen(
        topBar = { TopBar(title, nav = NavIcon.Back, navLabel = stringResource(R.string.diary_back), onNav = onBack) },
        scroll = false,
    ) {
        Centered(content)
    }
}

/** [content] in the middle of what's left of the column (a StatusBlock, a spinner). */
@Composable
internal fun ColumnScope.Centered(content: @Composable () -> Unit) {
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { content() }
}
