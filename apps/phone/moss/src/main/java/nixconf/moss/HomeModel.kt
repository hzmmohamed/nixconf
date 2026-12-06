package nixconf.moss

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import nixconf.core.fleet.BatteryClient
import nixconf.core.fleet.Fleet
import nixconf.core.fleet.RouteClient
import nixconf.core.fleet.load
import nixconf.moss.data.Apps
import nixconf.moss.data.Prefs
import nixconf.moss.data.StatusRepo
import nixconf.moss.data.get
import nixconf.moss.data.parseModelsLoaded
import nixconf.moss.data.parseSyncBehind
import nixconf.moss.data.vpnUp
import nixconf.moss.launch.LaunchResult
import nixconf.moss.launch.Setup
import nixconf.moss.launch.launch
import nixconf.moss.model.AppEntry
import nixconf.moss.model.Binding
import nixconf.moss.model.CommandEntry
import nixconf.moss.model.CommandSpec
import nixconf.moss.model.DeviceRow
import nixconf.moss.model.Entry
import nixconf.moss.model.Frecency
import nixconf.moss.model.Hint
import nixconf.moss.model.HintKey
import nixconf.moss.model.Hit
import nixconf.moss.model.HostEntry
import nixconf.moss.model.Recognizer
import nixconf.moss.model.ShortcutEntry
import nixconf.moss.model.Pt
import nixconf.moss.model.commands
import nixconf.moss.model.devices
import nixconf.moss.model.favourites
import nixconf.moss.model.hints
import nixconf.moss.model.rank
import nixconf.moss.model.resolve
import nixconf.moss.model.showClock
import nixconf.moss.model.templatesOf
import okhttp3.OkHttpClient

enum class Page { Home, Settings, Gestures, Record }

/** Moss's state and actions; one per home activity (the launcher is rarely recreated). */
class HomeModel(private val context: Context, private val scope: CoroutineScope) {
    val fleet: Fleet = Fleet.load(context)
    val prefs = Prefs(context)
    private val apps = Apps(context)
    private val http = OkHttpClient()
    private val frecency = Frecency { System.currentTimeMillis() }.apply { fromJson(prefs.frecency) }
    private val ownSettings = CommandEntry("moss", "Moss settings", CommandSpec.App(context.packageName))

    private fun url(host: String, service: String) =
        fleet.hosts.firstOrNull { it.name == host }?.services?.firstOrNull { it.name == service }?.url
    private fun anyUrl(service: String) = fleet.hosts.firstNotNullOfOrNull { h -> h.services.firstOrNull { it.name == service }?.url }

    val repo = StatusRepo(
        routes = { anyUrl("routes")?.let { RouteClient(http, it, 3).fetchAnswer() } },
        battery = { anyUrl("battery")?.let { BatteryClient(http, it, 3).fetch() } },
        sync = {
            prefs.syncthingKey.takeIf { it.isNotEmpty() }?.let { key ->
                get(http, "http://127.0.0.1:8384/rest/db/completion", mapOf("X-API-Key" to key))?.let(::parseSyncBehind)
            }
        },
        models = { anyUrl("llama")?.let { u -> get(http, u)?.let(::parseModelsLoaded) } },
        vpn = { vpnUp(context.getSystemService(ConnectivityManager::class.java)) },
        now = { System.currentTimeMillis() },
    )

    var page by mutableStateOf(Page.Home)
    var query by mutableStateOf("")
    var searching by mutableStateOf(false)
    var sheet by mutableStateOf(false)
    var plate by mutableStateOf<String?>(null)
    var entries by mutableStateOf<List<Entry>>(emptyList())
        private set
    var hintList by mutableStateOf<List<Hint>>(emptyList())
        private set
    var deviceList by mutableStateOf<List<DeviceRow>>(emptyList())
        private set
    var checkedAt by mutableStateOf<String?>(null)
        private set
    var favouriteIds by mutableStateOf(prefs.favourites)
        private set
    var bindings by mutableStateOf(prefs.bindings)
        private set
    var hidden by mutableStateOf(prefs.hidden)
        private set
    var gestureFeedback by mutableStateOf(prefs.gestureFeedback)
        private set
    /** The device sheet row whose actions are open (spec §5.6), if any. */
    var hostMenu by mutableStateOf<String?>(null)
    var clock by mutableStateOf<Pair<String, String>?>(null)
        private set
    private var recognizer = Recognizer(templatesOf(bindings))

    private val byId get() = entries.associateBy { it.id }
    val favouriteEntries get() = favourites(favouriteIds, byId.keys).mapNotNull { byId[it] }
    val hits: List<Hit> get() = rank(query, entries.filter { it.id !in hidden }, frecency.scores())

    fun start() {
        apps.start()
        scope.launch {
            combine(apps.apps, apps.shortcuts) { a, s -> a + s }.collect { list ->
                entries = list + commands(fleet) + ownSettings +
                    fleet.hosts.filter { "phone" !in it.roles }.map { HostEntry(it.name, it.roles.firstOrNull().orEmpty()) }
            }
        }
        scope.launch {
            repo.snapshot.collect { s ->
                hintList = hints(s, fleet)
                deviceList = devices(s, fleet)
                checkedAt = s.routes?.at?.let { DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).format(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault())) }
            }
        }
    }

    fun stop() = apps.stop()

    /** Home became visible: clock, then a status pull (at most every 30 s). */
    fun onShown() {
        updateClock()
        repo.tick()
        scope.launch { repo.refresh() }
    }

    fun updateClock() {
        val now = LocalDateTime.now()
        clock = if (showClock(now, prefs.clock)) {
            DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).format(now) to
                DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(now)
        } else {
            null
        }
    }

    /** Home pressed while home shows: back to the quiet page. */
    fun reset() {
        query = ""
        searching = false
        sheet = false
        page = Page.Home
    }

    fun open(e: Entry) {
        frecency.record(e.id)
        prefs.frecency = frecency.toJson()
        when (e) {
            is AppEntry -> runCatching { apps.launch(e) }.onFailure { toast("Can't open ${e.label}") }
            is ShortcutEntry -> runCatching { apps.launch(e) }.onFailure { toast("Can't open ${e.label}") }
            is HostEntry -> {
                query = ""
                searching = false
                sheet = true
                hostMenu = e.name
            }
            is CommandEntry -> if (e === ownSettings || (e.spec as? CommandSpec.App)?.pkg == context.packageName) {
                page = Page.Settings
            } else {
                when (val r = launch(context, e.spec)) {
                    LaunchResult.Ok -> if ((e.spec as? CommandSpec.Termux)?.background == true) toast("Sent: ${e.label}")
                    is LaunchResult.Missing -> toast("${appName(r.pkg) ?: e.label} is not installed")
                    is LaunchResult.NeedsSetup -> {
                        toast(if (r.what == Setup.TERMUX_PERMISSION) "Allow Moss to run commands in Termux" else "Couldn't start Termux: open it once, then try again")
                        page = Page.Settings
                    }
                }
            }
        }
        if (e !is HostEntry && !(e is CommandEntry && page != Page.Home)) {
            query = ""
            searching = false
        }
    }

    /** Long-press on a hint: what it's about (spec §5.3). */
    fun openHint(h: Hint) {
        when (h.key) {
            HintKey.AGENTS -> (url("butternut", "t3") ?: anyUrl("t3"))?.let { launch(context, CommandSpec.Url(it)) }
            HintKey.SYNC -> launch(context, CommandSpec.App("com.github.catfriend1.syncthingandroid"))
            HintKey.TAILNET -> launch(context, CommandSpec.App("com.tailscale.ipn"))
            else -> sheet = true
        }
    }

    /** A drawn stroke; true when it matched and opened something (the canvas ticks). */
    fun onStroke(points: List<Pt>, density: Float): Boolean {
        val m = recognizer.recognise(points, density) ?: return false
        val b = bindings.firstOrNull { it.gestureName == m.name } ?: return false
        val target = resolve(b, byId) ?: run {
            toast("That gesture's app is gone")
            return false
        }
        if (gestureFeedback.showsName) plate = target.label
        open(target)
        return true
    }

    fun setFeedback(f: nixconf.moss.model.GestureFeedback) {
        gestureFeedback = f
        prefs.gestureFeedback = f
    }

    fun toggleFavourite(id: String) {
        val next = nixconf.moss.model.toggleFavourite(favouriteIds, id, byId.keys)
        if (next == null) {
            toast("Home holds six: remove one first")
            return
        }
        favouriteIds = next
        prefs.favourites = next
    }

    fun moveFavouriteUp(id: String) {
        val i = favouriteIds.indexOf(id)
        if (i <= 0) return
        favouriteIds = favouriteIds.toMutableList().apply { add(i - 1, removeAt(i)) }
        prefs.favourites = favouriteIds
    }

    fun hide(id: String) {
        hidden = hidden + id
        prefs.hidden = hidden
        if (id in favouriteIds) toggleFavourite(id)
    }

    fun unhide(id: String) {
        hidden = hidden - id
        prefs.hidden = hidden
    }

    fun actionsFor(host: String) = nixconf.moss.model.hostActions(fleet, host)

    private fun appName(pkg: String): String? = when (pkg) {
        "" -> null
        nixconf.moss.launch.TERMUX -> "Termux"
        "org.kde.kdeconnect_tp" -> "KDE Connect"
        "com.kunzisoft.keepass.free" -> "KeePassDX"
        "nixconf.grove" -> "Grove"
        else -> pkg
    }

    fun saveBinding(b: Binding) {
        bindings = bindings.filter { it.gestureName != b.gestureName } + b
        prefs.bindings = bindings
        recognizer = Recognizer(templatesOf(bindings))
    }

    fun removeBinding(name: String) {
        bindings = bindings.filter { it.gestureName != name }
        prefs.bindings = bindings
        recognizer = Recognizer(templatesOf(bindings))
    }

    fun entryFor(id: String): Entry? = byId[id]

    fun openSystem(action: String, data: Uri? = null) {
        try {
            context.startActivity(Intent(action, data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            toast("Not available on this phone")
        }
    }

    fun openAppDetails() = openSystem(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}
