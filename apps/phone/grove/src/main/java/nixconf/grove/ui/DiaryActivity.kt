package nixconf.grove.ui

import android.Manifest
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.io.File
import java.io.FileOutputStream
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.ui.GroveSwitch
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Screen
import nixconf.core.ui.TopBar
import nixconf.core.ui.showPaper
import nixconf.grove.DiaryLog
import nixconf.grove.Entry
import nixconf.grove.EntryStore
import nixconf.grove.GroveServices
import nixconf.grove.Listed
import nixconf.grove.NudgeSettings
import nixconf.grove.Nudges
import nixconf.grove.R
import nixconf.grove.RecordActivity
import nixconf.grove.RecoveryKey
import nixconf.grove.exportSealed
import nixconf.grove.keyBanner
import nixconf.grove.keyStatusOf
import nixconf.grove.needsUnlock
import nixconf.grove.sortKey

/**
 * The diary's own home: unlock (Keystore-backed device key, biometric/device-credential),
 * and a small back stack of pages ([PageStack]): Home (HomeScreen.kt), one entry
 * (EntryScreen.kt), Write (WriteScreen.kt), and Settings with Hidden entries. Its own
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

@Composable
private fun Root(app: GroveServices, activity: DiaryActivity) {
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
        pages.removeState(stack.last().encode())
        stack = next
        // What was changed up there (a mood, a new typed entry) shows on the way back.
        if (next.last() == Page.Home) reload()
    }

    // Registered before any page's own handler, so Write (discard first) and an open Edit
    // card (Done first) get Back before this does.
    BackHandler(enabled = stack.size > 1) { back() }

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
                    homeState = homeState,
                    banner = banner,
                    snackbar = snackbar,
                    onDismissKeyLost = { app.keys.dismissKeyLost(); keyLostDismissed = true; reload() },
                    onOpenEntry = { open(Page.Entry(it)) },
                    onRecord = { activity.startActivity(RecordActivity.intentFor(activity, RecordActivity.SOURCE_APP)) },
                    onWrite = { open(Page.Write) },
                    onSettings = { open(Page.Settings) },
                    onUnlock = ::requestUnlock,
                )
                is Page.Entry -> EntryScreen(
                    app = app,
                    lifecycle = activity.lifecycle,
                    id = page.id,
                    globalReload = reloadToken,
                    onBack = ::back,
                    onHidden = { entryHidden(page.id) },
                    onRequestUnlock = ::requestUnlock,
                )
                Page.Write -> WriteScreen(app, activity.lifecycle, onLeave = ::back)
                Page.Settings -> SettingsScreen(
                    app,
                    notifyGranted = activity.notifyGranted,
                    onRequestNotifications = activity::requestNotifications,
                    onBack = ::back,
                    onHidden = { open(Page.Hidden) },
                )
                Page.Hidden -> HiddenScreen(
                    app,
                    listed,
                    onBack = ::back,
                    onReload = ::reload,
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

    // Phase 5 redraws this as the grouped list; for now the old content under a top bar.
    Screen(topBar = { TopBar(stringResource(R.string.diary_settings), nav = NavIcon.Back, navLabel = stringResource(R.string.diary_back), onNav = onBack) }) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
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

    // Phase 5 redraws this; for now the old content under a top bar.
    Screen(
        topBar = { TopBar(stringResource(R.string.diary_hidden_entries), nav = NavIcon.Back, navLabel = stringResource(R.string.diary_back), onNav = onBack) },
        scroll = false,
    ) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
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
}

private val ENTRY_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM")

private fun formatEntryDate(entry: Entry): String =
    Instant.ofEpochMilli(entry.recordedAt).atZone(ZoneId.of(entry.zone)).toLocalDate().format(ENTRY_DATE_FORMAT)
