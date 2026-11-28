package nixconf.phone.diary.ui

import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.phone.AppServices
import nixconf.phone.R
import nixconf.phone.diary.About
import nixconf.phone.diary.Codec
import nixconf.phone.diary.DiaryLog
import nixconf.phone.diary.Entry
import nixconf.phone.diary.EntryStore
import nixconf.phone.diary.KeyStatus
import nixconf.phone.diary.Kind
import nixconf.phone.diary.Listed
import nixconf.phone.diary.Mood
import nixconf.phone.diary.OpusPlayer
import nixconf.phone.diary.RecordActivity
import nixconf.phone.diary.RecoveryKey
import nixconf.phone.diary.State
import nixconf.phone.diary.exportSealed
import nixconf.phone.diary.keyStatusMessage
import nixconf.phone.diary.keyStatusOf
import nixconf.phone.diary.needsUnlock
import nixconf.phone.diary.sortKey
import nixconf.phone.ui.NixconfTheme

/**
 * The diary's own home: unlock (Keystore-backed device key, biometric/device-credential),
 * the key status banner (Task 6 copy), the week strip, Record/Write-instead, the entry list,
 * one entry's playback/mood/about/hide, and Settings (recovery key, hidden entries, export).
 * Its own launcher entry (manifest) - separate from [RecordActivity] (capture, which never
 * needs unlock) and the keyboard's own app screen.
 *
 * All Keystore/crypto/IO work (listing, opening an entry, (un)hiding, export) runs on
 * [Dispatchers.IO]; [AppServices.diaryKeys] / [AppServices.diaryStore] are the shared Task 6/7
 * instances, never re-created here.
 */
class DiaryActivity : ComponentActivity() {
    private lateinit var app: AppServices

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = AppServices.of(this)
        setContent { NixconfTheme { Root(app, this) } }
    }
}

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

/** What [loadEntries] found: either the list, or "ask for unlock first" - never both. */
private sealed interface LoadResult {
    data class Loaded(val listed: List<Listed>) : LoadResult
    data object NeedsUnlock : LoadResult
}

/**
 * [EntryStore.list], after unwrapping the private key - R: "DiaryActivity tries
 * diaryStore.list(diaryKeys.privateKey()); if any Listed.cause satisfies needsUnlock(cause)
 * (or privateKey() throws needing unlock), show the platform BiometricPrompt, then reload."
 */
private suspend fun loadEntries(app: AppServices): LoadResult = withContext(Dispatchers.IO) {
    val privateKey = try {
        app.diaryKeys.privateKey()
    } catch (e: Exception) {
        if (needsUnlock(e)) return@withContext LoadResult.NeedsUnlock
        throw e
    }
    val listed = app.diaryStore.list(privateKey)
    if (listed.any { needsUnlock(it.cause) }) LoadResult.NeedsUnlock else LoadResult.Loaded(listed)
}

/** Same shape as [loadEntries], for a single entry ([EntryStore.openForRead]). */
private sealed interface EntryLoadResult {
    data class Loaded(val readEntry: EntryStore.ReadEntry) : EntryLoadResult
    data object NeedsUnlock : EntryLoadResult
}

private suspend fun loadEntry(app: AppServices, id: String): EntryLoadResult = withContext(Dispatchers.IO) {
    val privateKey = try {
        app.diaryKeys.privateKey()
    } catch (e: Exception) {
        if (needsUnlock(e)) return@withContext EntryLoadResult.NeedsUnlock
        throw e
    }
    try {
        EntryLoadResult.Loaded(app.diaryStore.openForRead(id, privateKey))
    } catch (e: Exception) {
        if (needsUnlock(e)) EntryLoadResult.NeedsUnlock else throw e
    }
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

@Composable
private fun Root(app: AppServices, activity: ComponentActivity) {
    var screenKind by rememberSaveable { mutableStateOf(SCREEN_HOME) }
    var screenPayload by rememberSaveable { mutableStateOf<String?>(null) }
    val screen = decodeScreen(screenKind, screenPayload)
    fun navigate(s: Screen) {
        val (kind, payload) = s.encode()
        screenKind = kind
        screenPayload = payload
    }

    var listed by remember { mutableStateOf<List<Listed>>(emptyList()) }
    var needsUnlockUi by remember { mutableStateOf(false) }
    var reloadToken by remember { mutableStateOf(0) }
    fun reload() {
        reloadToken++
    }

    LaunchedEffect(reloadToken) {
        when (val result = loadEntries(app)) {
            is LoadResult.Loaded -> {
                listed = result.listed
                needsUnlockUi = false
            }
            LoadResult.NeedsUnlock -> needsUnlockUi = true
        }
    }

    if (needsUnlockUi) {
        LaunchedEffect(Unit) {
            showBiometricUnlock(activity, onSuccess = { reload() }, onFailure = {})
        }
    }

    val keyMessage = keyStatusMessage(app.diaryKeys.status())
    val recoverySet = app.diaryKeys.recoveryPem != null
    val keyLost = listed.any { keyStatusOf(it.cause, recoverySet) == KeyStatus.DeviceKeyLost }

    Surface(Modifier.fillMaxSize()) {
        when (val s = screen) {
            Screen.Home -> HomeScreen(
                listed = listed,
                keyMessage = keyMessage,
                keyLost = keyLost,
                onDismissKeyLost = { app.diaryKeys.dismissKeyLost(); reload() },
                onOpenEntry = { navigate(Screen.EntryDetail(it)) },
                onRecord = { activity.startActivity(RecordActivity.intentFor(activity, RecordActivity.SOURCE_APP)) },
                onSettings = { navigate(Screen.Settings) },
                onWriteInstead = { navigate(Screen.Typed) },
            )
            is Screen.EntryDetail -> EntryScreen(app, activity, s.id, onBack = { navigate(Screen.Home); reload() })
            Screen.Settings -> SettingsScreen(app, onBack = { navigate(Screen.Home) }, onHidden = { navigate(Screen.Hidden) })
            Screen.Hidden -> HiddenScreen(app, listed, onBack = { navigate(Screen.Settings) }, onReload = ::reload)
            Screen.Typed -> TypedEntryScreen(app, onDone = { navigate(Screen.Home); reload() })
        }
    }
}

@Composable
private fun HomeScreen(
    listed: List<Listed>,
    keyMessage: String?,
    keyLost: Boolean,
    onDismissKeyLost: () -> Unit,
    onOpenEntry: (String) -> Unit,
    onRecord: () -> Unit,
    onSettings: () -> Unit,
    onWriteInstead: () -> Unit,
) {
    val visible = listed.mapNotNull { it.entry }.filter { !it.hidden }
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
            TextButton(onClick = onSettings) { Text(stringResource(R.string.diary_settings)) }
        }
        if (keyMessage != null) {
            Text(keyMessage, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error)
        }
        // Shown only when status() itself hasn't already caught up with DeviceKeyLost (it will,
        // once warmUp()'s probe runs) - otherwise keyMessage above already says the same thing.
        if (keyLost && keyMessage != keyStatusMessage(KeyStatus.DeviceKeyLost)) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(keyStatusMessage(KeyStatus.DeviceKeyLost).orEmpty(), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onDismissKeyLost) { Text(stringResource(R.string.diary_key_lost_dismiss)) }
            }
        }
        WeekStripRow(days, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onRecord, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.diary_record_button)) }
            OutlinedButton(onClick = onWriteInstead, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.diary_write_instead))
            }
        }
        if (sorted.isEmpty()) {
            Text(stringResource(R.string.diary_no_entries), Modifier.padding(16.dp))
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
                items(sorted, key = { it.id }) { entry -> EntryRow(entry, onClick = { onOpenEntry(entry.id) }) }
            }
        }
    }
}

@Composable
private fun EntryRow(entry: Entry, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clickable(onClick = onClick)) {
        Column(Modifier.padding(12.dp).fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatEntryDate(entry), style = MaterialTheme.typography.bodyMedium)
                Text(formatDuration(entry.durationMs), style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.kind.name, style = MaterialTheme.typography.bodySmall)
                entry.mood?.scale?.let { Text("Mood $it", style = MaterialTheme.typography.bodySmall) }
                if (entry.state == State.Interrupted) {
                    Text(
                        stringResource(R.string.diary_entry_interrupted),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun EntryScreen(app: AppServices, activity: ComponentActivity, id: String, onBack: () -> Unit) {
    var readEntry by remember { mutableStateOf<EntryStore.ReadEntry?>(null) }
    var needsUnlockUi by remember { mutableStateOf(false) }
    var reloadToken by remember { mutableStateOf(0) }
    var player by remember { mutableStateOf<OpusPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(id, reloadToken) {
        when (val result = loadEntry(app, id)) {
            is EntryLoadResult.Loaded -> {
                player?.release()
                readEntry = result.readEntry
                player = OpusPlayer(result.readEntry)
                playing = false
                needsUnlockUi = false
            }
            EntryLoadResult.NeedsUnlock -> needsUnlockUi = true
        }
    }

    DisposableEffect(Unit) {
        onDispose { player?.release() }
    }

    if (needsUnlockUi) {
        LaunchedEffect(Unit) {
            showBiometricUnlock(activity, onSuccess = { reloadToken++ }, onFailure = {})
        }
    }

    val entry = readEntry?.entry
    if (entry == null) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.diary_back)) }
            if (!needsUnlockUi) CircularProgressIndicator()
        }
        return
    }

    val positionFlow = remember(player) { player?.positionMs ?: MutableStateFlow(0L) }
    val positionMs by positionFlow.collectAsState()

    fun updateAbout(about: About?) {
        scope.launch {
            withContext(Dispatchers.IO) { readEntry?.update { it.copy(about = about) } }
            reloadToken++
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.diary_back)) }
        Text(formatEntryDate(entry), style = MaterialTheme.typography.titleLarge)
        if (entry.state == State.Interrupted) {
            Text(stringResource(R.string.diary_entry_interrupted), color = MaterialTheme.colorScheme.error)
        }

        if (entry.codec != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = {
                    val p = player ?: return@Button
                    if (playing) p.pause() else p.play()
                    playing = !playing
                }) { Text(if (playing) stringResource(R.string.diary_entry_pause) else stringResource(R.string.diary_entry_play)) }
                Text("${formatDuration(positionMs)} / ${formatDuration(entry.durationMs)}")
            }
        } else {
            entry.text?.let { Text(it) }
        }

        MoodSection(entry, onSave = { mood ->
            scope.launch {
                withContext(Dispatchers.IO) { readEntry?.update { it.copy(mood = mood) } }
                reloadToken++
            }
        })

        Text(aboutLabel(entry.about))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { updateAbout(null) }) { Text(stringResource(R.string.diary_about_now)) }
            TextButton(onClick = { updateAbout(About.Day(LocalDate.now().toString())) }) { Text(stringResource(R.string.diary_about_today)) }
            TextButton(onClick = {
                updateAbout(About.Day(LocalDate.now().minusDays(1).toString()))
            }) { Text(stringResource(R.string.diary_about_yesterday)) }
        }

        OutlinedButton(onClick = {
            scope.launch {
                withContext(Dispatchers.IO) { app.diaryStore.setHidden(id, true, app.diaryKeys.privateKey()) }
                onBack()
            }
        }) { Text(stringResource(R.string.diary_hide)) }
    }
}

@Composable
private fun MoodSection(entry: Entry, onSave: (Mood?) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        MoodPicker(
            onSkip = { editing = false },
            onSave = { choice ->
                onSave(choice.toMood())
                editing = false
            },
        )
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val summary = entry.mood?.let { m ->
                val words = if (m.words.isEmpty()) "" else " (${m.words.joinToString()})"
                "Mood: ${m.scale ?: "-"}$words"
            } ?: stringResource(R.string.diary_entry_no_mood)
            Text(summary)
            TextButton(onClick = { editing = true }) { Text(stringResource(R.string.diary_entry_edit_mood)) }
        }
    }
}

@Composable
private fun SettingsScreen(app: AppServices, onBack: () -> Unit, onHidden: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pemInput by remember { mutableStateOf("") }
    var recoveryError by remember { mutableStateOf<String?>(null) }
    var recoveryFingerprint by remember {
        mutableStateOf(currentRecoveryFingerprint(app))
    }
    var exportStatus by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.diary_back)) }
        Text(stringResource(R.string.diary_settings), style = MaterialTheme.typography.titleLarge)

        Text(stringResource(R.string.diary_recovery_key_title), style = MaterialTheme.typography.titleMedium)
        val fp = recoveryFingerprint
        if (fp != null) {
            Text(stringResource(R.string.diary_recovery_key_fingerprint, fp))
            OutlinedButton(onClick = {
                app.diaryKeys.recoveryPem = null
                recoveryFingerprint = null
            }) { Text(stringResource(R.string.diary_recovery_key_remove)) }
        } else {
            OutlinedTextField(
                value = pemInput,
                onValueChange = { pemInput = it; recoveryError = null },
                label = { Text(stringResource(R.string.diary_recovery_key_paste_label)) },
                modifier = Modifier.fillMaxWidth(),
            )
            recoveryError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = {
                try {
                    app.diaryKeys.recoveryPem = pemInput
                    recoveryFingerprint = currentRecoveryFingerprint(app)
                    pemInput = ""
                } catch (e: IllegalArgumentException) {
                    recoveryError = e.message
                }
            }) { Text(stringResource(R.string.diary_recovery_key_save)) }
        }

        Text(stringResource(R.string.diary_nudge_times_placeholder), style = MaterialTheme.typography.bodySmall)

        OutlinedButton(onClick = onHidden, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.diary_hidden_entries)) }

        Button(onClick = {
            scope.launch {
                exportStatus = context.getString(R.string.diary_exporting)
                try {
                    val uri = withContext(Dispatchers.IO) { exportAndWriteZip(context) }
                    exportStatus = null
                    shareExport(context, uri)
                } catch (e: java.io.IOException) {
                    DiaryLog.w("export failed: ${e.javaClass.simpleName}")
                    exportStatus = context.getString(R.string.diary_export_failed)
                }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.diary_export)) }
        exportStatus?.let { Text(it) }
    }
}

private fun currentRecoveryFingerprint(app: AppServices): String? =
    app.diaryKeys.recoveryPem?.let { pem -> RecoveryKey.parsePem(pem).getOrNull()?.let(RecoveryKey::fingerprint) }

private val EXPORT_FILE_STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")

// Writes a fresh export zip to cacheDir/export, deleting any older ones first (one export at
// a time is all the share sheet needs) - never anything but ciphertext, see exportSealed.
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
private fun HiddenScreen(app: AppServices, listed: List<Listed>, onBack: () -> Unit, onReload: () -> Unit) {
    val scope = rememberCoroutineScope()
    val hidden = remember(listed) { listed.mapNotNull { it.entry }.filter { it.hidden }.sortedByDescending { it.sortKey() } }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.diary_back)) }
        Text(stringResource(R.string.diary_hidden_entries), style = MaterialTheme.typography.titleLarge)
        if (hidden.isEmpty()) {
            Text(stringResource(R.string.diary_no_hidden_entries), Modifier.padding(top = 8.dp))
        } else {
            LazyColumn {
                items(hidden, key = { it.id }) { entry ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(formatEntryDate(entry))
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { app.diaryStore.setHidden(entry.id, false, app.diaryKeys.privateKey()) }
                                onReload()
                            }
                        }) { Text(stringResource(R.string.diary_unhide)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TypedEntryScreen(app: AppServices, onDone: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.diary_write_instead), style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.diary_typed_placeholder)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            enabled = text.isNotBlank() && !saving,
            onClick = {
                saving = true
                val toSave = text
                scope.launch {
                    withContext(Dispatchers.IO) {
                        // create() needs a non-null Codec; a typed entry has no audio, so the
                        // codec is cleared right back out before finish() - no audio.pdy is
                        // ever written (appendAudio is never called).
                        val open = app.diaryStore.create(Kind.typed, Codec.pcm_s16le, ZoneId.systemDefault().id)
                        open.update { it.copy(codec = null, text = toSave) }
                        open.finish(0)
                    }
                    onDone()
                }
            },
        ) { Text(stringResource(R.string.diary_save)) }
    }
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

private fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
