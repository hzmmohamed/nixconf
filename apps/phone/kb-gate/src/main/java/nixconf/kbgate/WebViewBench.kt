package nixconf.kbgate

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat

/** Where the APK's assets are served to a WebView: a secure origin (WebCrypto, ES modules). */
const val ASSET_ORIGIN = "https://appassets.androidplatform.net/assets/"

fun assetLoader(context: Context): WebViewAssetLoader =
    WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context)).build()

/** The assets client every gate WebView uses: only the APK's own files, nothing from the network. */
class AssetClient(context: Context, private val onLoaded: (String) -> Unit = {}) : WebViewClient() {
    private val loader = assetLoader(context)

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        loader.shouldInterceptRequest(request.url)

    override fun onPageFinished(view: WebView, url: String) = onLoaded(url)
}

fun webViewVersion(context: Context): String =
    WebViewCompat.getCurrentWebViewPackage(context)?.let { "${it.packageName} ${it.versionName}" } ?: "unknown"

private fun since(start: Long) = (SystemClock.elapsedRealtimeNanos() - start) / 1e6

/**
 * kb's fold in a bare WebView: fold.html loads fold.js, `gateRun()` runs the bench then the
 * vectors and calls back through `GateHost`. What the bench built stays held in the renderer
 * until [release], so its memory can be read from adb while the result is on screen.
 */
class WebViewBench(private val context: Context) {
    var webView: WebView? = null
        private set
    private val main = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    fun start(progress: (String) -> Unit, done: (Result<EngineRun>) -> Unit) {
        release()
        val sampler = PssSampler()
        sampler.start()
        val start = SystemClock.elapsedRealtimeNanos()
        var coldStart = 0.0
        val view = WebView(context)
        webView = view
        view.settings.javaScriptEnabled = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun mark(@Suppress("UNUSED_PARAMETER") phase: String) {
                    sampler.sample()
                }

                @JavascriptInterface
                fun result(text: String) {
                    sampler.stop()
                    main.post { done(runCatching { toRun(text, coldStart, sampler) }) }
                }
            },
            "GateHost",
        )
        view.webViewClient = AssetClient(context) { url ->
            if (url.endsWith("fold.html") && coldStart == 0.0) {
                coldStart = since(start)
                progress("WebView: folding the log, then the vectors")
                view.evaluateJavascript("gateRun()", null)
            }
        }
        progress("WebView ${webViewVersion(context)}: loading fold.html")
        view.loadUrl(ASSET_ORIGIN + "fold.html")
    }

    private fun toRun(text: String, coldStart: Double, sampler: PssSampler): EngineRun {
        val o = parseObject(text)
        if (o["ok"]?.toString() != "true") error("the page failed: ${o["error"]}")
        val bench = parseBench(o.getValue("bench").toString())
        val vectors = parseVectors(o.getValue("vectors").toString())
        val heap = o["heap"]?.let { parseObject(it.toString()) }
        return EngineRun(
            engine = "WebView ${webViewVersion(context)} (V8, renderer process)",
            coldStartMs = coldStart,
            events = bench.events,
            objects = bench.objects,
            links = bench.links,
            ms = bench.ms,
            vectorsPassed = vectors.passed,
            vectorsTotal = vectors.total,
            vectorFailures = vectors.failures,
            peakMb = null,
            memoryNotes = listOf(
                "peak memory not measured by the app: the fold runs in the WebView's sandboxed renderer process, which an app " +
                    "cannot read. Its data is held now: run `adb shell dumpsys meminfo | grep -i sandboxed` and send the PSS line",
                "this app process (no renderer): %.0f MB before, %.0f MB peak (Debug.getPss)".format(
                    kbToMb(sampler.baselineKb), kbToMb(sampler.peakKb),
                ),
                "performance.memory (bucketed by Chromium, not judged): peak used ${heap?.get("peakUsed")} B, total ${heap?.get("peakTotal")} B",
            ),
        )
    }

    /** Drops what the bench holds and the WebView itself. */
    fun release() {
        webView?.let {
            it.evaluateJavascript("kbGate && kbGate.release()", null)
            it.destroy()
        }
        webView = null
    }
}
