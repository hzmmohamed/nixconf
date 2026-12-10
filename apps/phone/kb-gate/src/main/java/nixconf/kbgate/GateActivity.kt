package nixconf.kbgate

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import nixconf.core.ui.NixconfTheme

/** Screen 1 (the fold benchmark) and the doors to screen 2 (kb's web pages). */
class GateActivity : ComponentActivity() {
    private lateinit var webBench: WebViewBench

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        webBench = WebViewBench(this)
        setContent { NixconfTheme { Surface(Modifier.fillMaxSize()) { GateScreen() } } }
    }

    override fun onDestroy() {
        webBench.release()
        super.onDestroy()
    }

    private fun has(asset: String) = runCatching { assets.open(asset).close() }.isSuccess

    private fun gateInfo(): String =
        runCatching { assets.open("gate.json").bufferedReader().use { it.readText() } }
            .map { parseObject(it).let { o -> "kb ${o["rev"]?.toString()?.trim('"')}, ${o["events"]} events, ${o["vectors"]} vectors" } }
            .getOrDefault("no bundle")

    private fun header(): List<String> = listOf(
        "kb gate ${packageManager.getPackageInfo(packageName, 0).versionName} · ${gateInfo()}",
        "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · " +
            "${Runtime.getRuntime().availableProcessors()} cores · ${webViewVersion(this)}",
        "Thresholds (K2 revision §7) at 25,000 events: full decode ≤ 3 s, re-projection ≤ 1 s, peak ≤ 150 MB.",
    )

    @Composable
    private fun GateScreen() {
        val scope = rememberCoroutineScope()
        val bundled = remember { has("fold.js") && has("log.ndjson") }
        var status by remember { mutableStateOf(if (bundled) "Ready. For cold numbers, force-stop the app between runs." else "") }
        var busy by remember { mutableStateOf(false) }
        var webRun by remember { mutableStateOf<EngineRun?>(null) }
        var quickRun by remember { mutableStateOf<EngineRun?>(null) }
        var webHeld by remember { mutableStateOf(false) }
        val runs = listOfNotNull(webRun, quickRun)

        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("kb gate", style = MaterialTheme.typography.headlineSmall)
            header().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (!bundled) {
                Text(
                    "Built without kb's bundle (-PkbGateAssets): nothing to measure. Build with `phone-app build kb-gate`.",
                    color = MaterialTheme.colorScheme.error,
                )
            }

            HorizontalDivider()
            Text("1 · Fold benchmark", style = MaterialTheme.typography.titleMedium)
            Text(
                "kb's real fold (@kb/fold, @kb/model) over a synthetic 25,003-event log with real ids, " +
                    "then the committed fold vectors in both event orders.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = bundled && !busy, onClick = {
                    busy = true
                    webBench.start(progress = { status = it }) { result ->
                        busy = false
                        result.onSuccess { webRun = it; webHeld = true; status = "WebView done; its data is held (see the memory note)." }
                            .onFailure { status = "WebView failed: ${it.message}" }
                    }
                }) { Text("Run in WebView") }
                Button(enabled = bundled && !busy, onClick = {
                    busy = true
                    scope.launch {
                        runCatching { runQuickJs(this@GateActivity) { status = it } }
                            .onSuccess { quickRun = it; status = "QuickJS done." }
                            .onFailure { status = "QuickJS failed: ${it.message}" }
                        busy = false
                    }
                }) { Text("Run in QuickJS") }
            }
            Text(status, style = MaterialTheme.typography.bodyMedium)
            // The bench's WebView, attached so it runs as a visible page would (a sliver).
            webBench.webView?.let { view ->
                AndroidView(
                    factory = { view.also { (it.parent as? ViewGroup)?.removeView(it) } },
                    modifier = Modifier.fillMaxWidth().height(24.dp),
                )
            }
            if (webHeld) {
                OutlinedButton(onClick = { webBench.release(); webHeld = false; status = "WebView released." }) {
                    Text("Release the WebView's data")
                }
            }
            runs.forEach { Results(it) }
            if (runs.isNotEmpty()) {
                Button(onClick = {
                    val clipboard = getSystemService(ClipboardManager::class.java)
                    clipboard.setPrimaryClip(ClipData.newPlainText("kb gate", report(header(), runs)))
                    status = "Copied. Paste it back to the thread."
                }) { Text("Copy results") }
            }

            HorizontalDivider()
            Text("2 · Web prototype", style = MaterialTheme.typography.titleMedium)
            Text(
                "kb's web screens full screen, everything in the page: the Desk over the in-memory sample kb (written " +
                    "through the core's writer at open), Learn over the canvas fixtures. Judge scrolling, the keyboard " +
                    "with Arabic (search, Save), Back, and pinch and pan on Learn's canvas.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = has("desk.html"), onClick = { open("desk.html") }) { Text("Open the Desk") }
                Button(enabled = has("learn.html"), onClick = { open("learn.html") }) { Text("Open Learn") }
            }
        }
    }

    private fun open(page: String) =
        startActivity(Intent(this, WebPrototypeActivity::class.java).putExtra(WebPrototypeActivity.PAGE, page))

    @Composable
    private fun Results(run: EngineRun) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(run.engine, style = MaterialTheme.typography.titleSmall)
            rows(run).forEach { r ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(r.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text(
                        listOf(r.value, r.threshold.takeIf { it.isNotEmpty() }?.let { "($it)" }, r.verdict?.mark)
                            .filterNotNull().joinToString(" "),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (r.verdict == Verdict.FAIL) FontWeight.Bold else FontWeight.Normal,
                        color = if (r.verdict == Verdict.FAIL) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            run.vectorFailures.forEach { Text("vector failed: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            run.memoryNotes.forEach { Text("· $it", style = MaterialTheme.typography.bodySmall) }
        }
    }
}
