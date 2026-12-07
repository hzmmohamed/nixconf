package nixconf.phone.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.ui.NixconfTheme
import nixconf.phone.AppServices
import nixconf.phone.LabStatus
import nixconf.phone.ModelStatus
import nixconf.phone.R
import nixconf.phone.drafts.DraftStatus
import nixconf.phone.drafts.Draft
import nixconf.phone.ime.draftEngineLabel
import nixconf.phone.lab.describe
import nixconf.phone.model.NotOnWifi
import nixconf.phone.profile.Profile
import nixconf.phone.profile.TtsModel
import nixconf.phone.speak.SpeakRun
import nixconf.phone.speak.describe
import nixconf.phone.update.AppRelease

/**
 * The app screen: microphone and notification permissions (the keyboard cannot ask), enabling
 * the keyboard, the profile URL and a server test, the on-phone model, and
 * the pending drafts (retry, copy, share the audio, discard), and app updates.
 */
class MainActivity : ComponentActivity() {
    private lateinit var app: AppServices
    private var micGranted by mutableStateOf(false)
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { micGranted = it }
    private var notifyGranted by mutableStateOf(false)
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { notifyGranted = it }

    // Written by the :tts process; read again on every resume.
    private var lastSpeak by mutableStateOf<SpeakRun?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = AppServices.of(this)
        setContent { NixconfTheme { Screen() } }
    }

    override fun onResume() {
        super.onResume()
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        notifyGranted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        app.onOpen()
        lastSpeak = app.lastSpeak()
    }

    @Composable
    private fun Screen() {
        val profile by app.profile.collectAsState()
        val model by app.modelStatus.collectAsState()
        val voice by app.voiceStatus.collectAsState()
        val pending by app.pending.collectAsState()
        val lab by app.lab.collectAsState()
        Surface(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 24.dp)) }
                item { KeyboardSection() }
                item { ProfileSection(profile) }
                item { ModelSection(model) }
                profile?.tts?.let { item { SpeakSection(voice, it) } }
                profile?.appUrl?.let { item { UpdateSection(it) } }
                profile?.lab?.let { item { LabSection(lab) } }
                drafts(pending)
                item { Text("", Modifier.padding(bottom = 24.dp)) }
            }
        }
    }

    @Composable
    private fun Section(title: String, content: @Composable () -> Unit) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                content()
            }
        }
    }

    @Composable
    private fun KeyboardSection() = Section("Keyboard") {
        if (!micGranted) {
            Text("The keyboard needs the microphone.")
            Button(onClick = { askMic.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Allow microphone") }
        }
        // Keep on still records without it, but its Stop notification stays hidden.
        if (!notifyGranted) {
            Text("Recording in the background shows a notification to stop it.")
            OutlinedButton(onClick = { askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                Text("Allow notifications")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }) {
                Text("Enable keyboard")
            }
            OutlinedButton(onClick = { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }) {
                Text("Switch keyboard")
            }
        }
    }

    @Composable
    private fun ProfileSection(profile: Profile?) = Section("Profile") {
        val scope = rememberCoroutineScope()
        var url by remember { mutableStateOf(app.profileUrl) }
        var results by remember { mutableStateOf<List<String>?>(null) }
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Profile URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        val fetched = app.profileFetchedMs()
        Text(
            if (profile == null) {
                "No profile yet"
            } else {
                "Fetched ${DateFormat.getDateTimeInstance().format(Date(fetched))} · " +
                    "${profile.servers.size} server(s) · ${profile.languages.joinToString()}"
            },
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                app.profileUrl = url
                app.onOpen(force = true)
            }) { Text("Save & fetch") }
            // Probe the profile and every server it lists; show what answers.
            OutlinedButton(onClick = {
                results = listOf("Testing…")
                scope.launch {
                    val before = app.profileFetchedMs()
                    app.profileUrl = url
                    app.onOpen(force = true).join()
                    val p = app.profile.value
                    val lines = p?.servers.orEmpty().map { s ->
                        async { "$s: " + if (app.whisper.probe(s)) "answers" else "no answer" }
                    }.awaitAll()
                    val head = if (app.profileFetchedMs() > before) "Profile: fetched" else "Profile: not reachable (using cached)"
                    results = listOf(head) + lines
                }
            }) { Text("Test") }
        }
        results?.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }

    @Composable
    private fun ModelSection(status: ModelStatus) = Section("On-phone model") {
        when (status) {
            ModelStatus.NoProfile -> Text("Waiting for the profile")
            ModelStatus.Ready -> Text("Parakeet ready (English, offline)")
            is ModelStatus.Missing -> {
                Text("Waiting for Wi-Fi · about 650 MB")
                // Not on Wi-Fi is the wait itself, not an error.
                status.error?.takeIf { it != NotOnWifi.MESSAGE }?.let {
                    Text("Last try: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Button(onClick = { app.downloadModel(force = true) }) { Text("Download on mobile data") }
            }
            is ModelStatus.Downloading -> {
                val mb = { b: Long -> b / 1_000_000 }
                Text("Downloading ${mb(status.done)} / ${mb(status.total)} MB")
                val total = status.total.coerceAtLeast(1)
                LinearProgressIndicator(progress = { status.done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    // Speak (speak/): the voice download, how to use it, and the last run's numbers
    // (the acceptance check: first audio within 2 s, RTF below 1).
    @Composable
    private fun SpeakSection(status: ModelStatus, model: TtsModel) = Section("Speak") {
        val voice = model.voice
        when (status) {
            ModelStatus.NoProfile -> Text("Waiting for the profile")
            ModelStatus.Ready -> {
                Text("$voice ready (English, offline)")
                Text(
                    "Select text in any app, then Speak in the selection menu, or share text to Speak.",
                    style = MaterialTheme.typography.bodySmall,
                )
                lastSpeak?.let { run ->
                    Text(
                        "Last (${if (run.via == "engine") "system voice" else "Speak"}, ${run.voice}): ${run.stats.describe()}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedButton(onClick = { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }) {
                    Text("System voice settings")
                }
            }
            is ModelStatus.Missing -> {
                Text("Waiting for Wi-Fi · about ${model.size / 1_000_000} MB")
                status.error?.takeIf { it != NotOnWifi.MESSAGE }?.let {
                    Text("Last try: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Button(onClick = { app.downloadVoice(force = true) }) { Text("Download on mobile data") }
            }
            is ModelStatus.Downloading -> {
                val mb = { b: Long -> b / 1_000_000 }
                Text(
                    when {
                        status.unpacking -> "Unpacking $voice ${100 * status.done / status.total.coerceAtLeast(1)}% · keep Pollen open"
                        status.done < status.total -> "Downloading $voice ${mb(status.done)} / ${mb(status.total)} MB"
                        else -> "Checking $voice…"
                    },
                )
                val total = status.total.coerceAtLeast(1)
                LinearProgressIndicator(progress = { status.done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    // The training lab: what this phone dictated and sent (the ledger), and what
    // the hub holds when its /api/stats answers. The game is a web page for now.
    @Composable
    private fun LabSection(lab: LabStatus) = Section("Lab") {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val c = lab.counts
        Text("On this phone", style = MaterialTheme.typography.labelLarge)
        Text("Dictations: ${c.today} today · ${c.week} this week · ${c.total} total")
        Text("${c.personal} personal · ${c.work} work", style = MaterialTheme.typography.bodySmall)
        Text("${c.uploaded} uploaded · ${lab.unsent} waiting", style = MaterialTheme.typography.bodySmall)
        lab.last?.let { Text("Last upload: ${describe(it, System.currentTimeMillis())}", style = MaterialTheme.typography.bodySmall) }
        if (lab.unsent > 0) {
            if (lab.unmetered) {
                OutlinedButton(onClick = { app.uploadToLab() }) { Text("Send now") }
            } else {
                Text("Waiting for Wi-Fi", style = MaterialTheme.typography.bodySmall, color = muted)
            }
        }
        val hub = lab.hub
        if (hub == null) {
            Text("Hub stats unavailable", style = MaterialTheme.typography.bodySmall, color = muted)
        } else {
            Text("On the hub", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            val n = { v: Int? -> v?.toString() ?: "–" }
            Text("Drafts: ${n(hub.fromPhone)} from phones · ${n(hub.total)} from all devices")
            Text("Suspects found: ${n(hub.suspects)}", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(hub.gameUrl)))
                } catch (e: android.content.ActivityNotFoundException) {
                    // No browser: nothing to open it in.
                }
            }) {
                Text("Lab · ${n(hub.cards)} cards")
            }
        }
    }

    // app.json (written by `phone-app publish`) offers a newer build; the
    // system installer asks the user to confirm.
    @Composable
    private fun UpdateSection(appUrl: String) {
        val scope = rememberCoroutineScope()
        val current = remember { packageManager.getPackageInfo(packageName, 0) }
        var release by remember { mutableStateOf<AppRelease?>(null) }
        var status by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(appUrl) {
            release = try {
                app.updater.check(appUrl, current.longVersionCode.toInt())
            } catch (e: java.io.IOException) {
                null
            }
        }
        val r = release ?: return
        Section("Update available") {
            Text("${current.versionName} → ${r.versionName}")
            Button(enabled = status == null, onClick = {
                if (!packageManager.canRequestPackageInstalls()) {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")),
                    )
                    return@Button
                }
                status = "Downloading…"
                scope.launch {
                    status = try {
                        val apk = app.updater.downloadVerified(r)
                        withContext(Dispatchers.IO) { app.updater.install(apk) }
                        null
                    } catch (e: java.io.IOException) {
                        "Update failed: ${e.message}"
                    }
                }
            }) { Text("Update") }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }

    private fun LazyListScope.drafts(pending: List<Draft>) {
        item { Text("Pending drafts (${pending.size})", style = MaterialTheme.typography.titleMedium) }
        if (pending.isEmpty()) item { Text("None: every recording reached a field.") }
        items(pending, key = { it.id }) { DraftCard(it) }
    }

    @Composable
    private fun DraftCard(draft: Draft) {
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val meta = listOfNotNull(
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(draft.createdMs)),
                    draft.language,
                    draftEngineLabel(draft.engine),
                )
                Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                Text(draft.text ?: "No text yet")
                draft.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Row {
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            val updated = app.session.retry(draft)
                            updated.text?.let(::copy)
                            busy = false
                            app.reloadPending()
                        }
                    }) { Text(if (busy) "Transcribing…" else "Retry") }
                    TextButton(enabled = draft.text != null, onClick = { draft.text?.let(::copy) }) { Text("Copy") }
                    TextButton(enabled = draft.audio.exists(), onClick = { share(draft) }) { Text("Share audio") }
                    TextButton(onClick = { discard(draft) }) { Text("Discard") }
                }
            }
        }
    }

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("dictation", text))
    }

    private fun share(draft: Draft) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", draft.audio)
        val send = Intent(Intent.ACTION_SEND)
            .setType("audio/wav")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Share recording"))
    }

    // CANCELLED, not deleted: pruned with the others after keepDays.
    private fun discard(draft: Draft) {
        app.scope.launch {
            try {
                app.drafts.update(draft.copy(status = DraftStatus.CANCELLED))
            } catch (e: java.io.IOException) {
                // Stays pending; shown again.
            }
            app.reloadPending()
        }
    }
}
