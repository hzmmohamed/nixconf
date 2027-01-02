package nixconf.moss

import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Process
import android.provider.AlarmClock
import android.provider.Settings
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.fleet.BatteryClient
import nixconf.core.fleet.Fleet
import nixconf.core.fleet.RouteClient
import nixconf.core.fleet.load
import nixconf.moss.data.AgentPushService
import nixconf.moss.data.Apps
import nixconf.moss.data.Brightness
import nixconf.moss.data.Files
import nixconf.moss.data.MediaSessions
import nixconf.moss.data.Prefs
import nixconf.moss.data.StatusRepo
import nixconf.moss.data.TermuxResults
import nixconf.moss.data.Wallpapers
import nixconf.moss.data.get
import nixconf.moss.data.parseModelsLoaded
import nixconf.moss.data.parseSyncBehind
import nixconf.moss.data.vpnUp
import nixconf.moss.launch.LaunchResult
import nixconf.moss.launch.Setup
import nixconf.moss.launch.launch
import nixconf.moss.model.AppEntry
import nixconf.moss.model.Background
import nixconf.moss.model.Binding
import nixconf.moss.model.CommandEntry
import nixconf.moss.model.CommandSpec
import nixconf.moss.model.DeviceRow
import nixconf.moss.model.Entry
import nixconf.moss.model.FileEntry
import nixconf.moss.model.SearchKind
import nixconf.moss.model.drawerList
import nixconf.moss.model.keepassSearch
import nixconf.moss.model.searchable
import nixconf.moss.model.Frecency
import nixconf.moss.model.GestureFeedback
import nixconf.moss.model.Hint
import nixconf.moss.model.HintKey
import nixconf.moss.model.Hit
import nixconf.moss.model.HostEntry
import nixconf.moss.model.Pt
import nixconf.moss.model.Recognizer
import nixconf.moss.model.ShortcutEntry
import nixconf.moss.model.commands
import nixconf.moss.model.devices
import nixconf.moss.model.fallback
import nixconf.moss.model.favourites
import nixconf.moss.model.hints
import nixconf.moss.model.isRemote
import nixconf.moss.model.needsConfirm
import nixconf.moss.model.rank
import nixconf.moss.model.resolve
import nixconf.moss.model.showClock
import nixconf.moss.model.templatesOf
import nixconf.moss.model.CalEvent
import nixconf.moss.model.CalendarInfo
import nixconf.moss.model.DayLine
import nixconf.moss.model.DiaryState
import nixconf.moss.model.HumanKind
import nixconf.moss.model.HumanLine
import nixconf.moss.model.Memory
import nixconf.moss.model.Place
import nixconf.moss.model.SunTone
import nixconf.moss.model.WEATHER_STALE_MS
import nixconf.moss.model.WEATHER_TTL_MS
import nixconf.moss.model.Weather
import nixconf.moss.model.WeatherOnHome
import nixconf.moss.model.capHints
import nixconf.moss.model.clockSuffix
import nixconf.moss.model.dayOf
import nixconf.moss.model.daySheet
import nixconf.moss.model.nextEvent
import nixconf.moss.model.todaysEvents
import nixconf.moss.model.humanLine
import nixconf.moss.model.notables
import nixconf.moss.model.nowWords
import nixconf.moss.model.parseCoordinates
import nixconf.moss.model.restUntil
import nixconf.moss.model.sunLine
import nixconf.moss.model.sunTimes
import nixconf.moss.model.sunTone
import nixconf.moss.model.weatherLine
import nixconf.moss.data.airUrl
import nixconf.moss.data.forecastUrl
import nixconf.moss.data.geocodeUrl
import nixconf.moss.data.memoriesUrl
import nixconf.moss.data.parseAir
import nixconf.moss.data.parseForecast
import nixconf.moss.data.parseGeocode
import nixconf.moss.data.parseMemories
import nixconf.moss.data.readDiary
import nixconf.moss.data.readNextAlarm
import nixconf.moss.data.readCalendarRows
import nixconf.moss.data.readCalendars
import okhttp3.OkHttpClient

enum class Page { Home, Settings, Gestures, Record, Apps, Help }

/** A paper snackbar: one line, at most one action, gone after 5 s (audit F23). */
data class Snack(val text: String, val action: String? = null, val error: Boolean = false, val onAction: () -> Unit = {})

/**
 * Moss's state and actions. One per process (MossState), so a theme switch or rotation that
 * recreates the activity keeps the query, the sheet and the last hints (audit F27).
 */
class HomeModel(private val context: Context, private val scope: CoroutineScope) {
    val fleet: Fleet = Fleet.load(context)
    val prefs = Prefs(context)
    private val apps = Apps(context, scope)
    private val http = OkHttpClient()
    private val files = Files(context)
    val brightness = Brightness(context, prefs)
    val wallpapers = Wallpapers(context, http)
    /** Now playing (design/moss-media): watched only while home is resumed (HomeActivity). */
    val media = MediaSessions(context, scope) { showSnack(it, error = true) }
    private val frecency = Frecency { System.currentTimeMillis() }.apply { fromJson(prefs.frecency) }
    private val ownSettings = CommandEntry("moss", "Moss settings", CommandSpec.App(context.packageName))
    private val pageCommands = listOf(
        CommandEntry("apps", "Apps: home and hidden", CommandSpec.App(context.packageName)),
        CommandEntry("help", "How Moss works", CommandSpec.App(context.packageName)),
        CommandEntry("dev", "Devices", CommandSpec.App(context.packageName)),
        CommandEntry("n", "Notifications", CommandSpec.App(context.packageName)),
        CommandEntry("sun", "Brightness: max (again: back)", CommandSpec.App(context.packageName)),
        CommandEntry("day", "Day: weather, sun, today's events", CommandSpec.App(context.packageName)),
        CommandEntry("cal", "Calendar: today's events (the day sheet)", CommandSpec.App(context.packageName)),
        CommandEntry("w", "Weather: now, today, tomorrow", CommandSpec.App(context.packageName)),
    )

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
        private set
    var searching by mutableStateOf(false)
    var sheet by mutableStateOf(false)
        private set
    var checking by mutableStateOf(false)
        private set
    var plate by mutableStateOf<String?>(null)
    var snack by mutableStateOf<Snack?>(null)
        private set
    /** The remote action waiting for its second Go (audit F1). */
    var armed by mutableStateOf<String?>(null)
        private set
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
    var aliases by mutableStateOf(prefs.aliases)
        private set
    var gestureFeedback by mutableStateOf(prefs.gestureFeedback)
        private set
    var background by mutableStateOf(prefs.background)
        private set
    var searchKinds by mutableStateOf(prefs.searchKinds)
        private set
    var fileFolders by mutableStateOf(prefs.fileFolders)
        private set
    private var fileEntries by mutableStateOf<List<FileEntry>>(emptyList())
    /** The brightness level while a two-finger slide (or `sun`) shows it, else null. */
    var brightnessShown by mutableStateOf<Float?>(null)
        private set
    var brightnessText by mutableStateOf("")
        private set
    var wallpaperVersion by mutableStateOf(0)
        private set
    /** The device sheet row whose actions are open (spec §5.6), if any. */
    var hostMenu by mutableStateOf<String?>(null)
    /** Hosts woken from the sheet → when (Devices.kt: "waking…", then "didn't wake"). */
    private var waking: Map<String, Long> = emptyMap()
    private var wakeJob: Job? = null
    var clock by mutableStateOf<Pair<String, String>?>(null)
        private set
    var isHome by mutableStateOf(true)
        private set
    // ---- ambient (design/moss-ambient, decisions 18–22) ----
    /** The one muted line above the favourites, or null (silence is the good state). */
    var human by mutableStateOf<HumanLine?>(null)
        private set
    /** The clock line's one suffix (event, sunset, alarm), shown even outside the clock's hours. */
    var suffix by mutableStateOf<String?>(null)
        private set
    /** "19° clear" after the date, when weather on home is "always in the clock" (19B). */
    var clockWeather by mutableStateOf<String?>(null)
        private set
    var sunTone by mutableStateOf(SunTone.DAY)
        private set
    var daySheetOpen by mutableStateOf(false)
        private set
    var dayLines by mutableStateOf<List<DayLine>>(emptyList())
        private set
    var place by mutableStateOf(prefs.place)
        private set
    var weatherOnHome by mutableStateOf(prefs.weatherOnHome)
        private set
    var sunPaper by mutableStateOf(prefs.sunPaper)
        private set
    private var weather: Weather? = loadWeather()
    private var diary: DiaryState? = null
    private var events: List<CalEvent> = emptyList()
    private var alarm: LocalDateTime? = null
    private var memories: List<Memory> = emptyList()
    private var ambientJob: Job? = null

    /** A target picked for a suggested gesture (Record opens with it). */
    var recordTarget by mutableStateOf<String?>(null)
    private var recognizer = Recognizer(templatesOf(bindings))
    private var snackJob: Job? = null
    private var started = false

    val byId by derivedStateOf { entries.associateBy { it.id } }
    /** The drawer's A–Z list (design/moss-drawer 10A). */
    val drawerApps by derivedStateOf { drawerList(entries, hidden) }
    val favouriteEntries by derivedStateOf { favourites(favouriteIds, byId.keys).mapNotNull { byId[it] } }
    private var frecencyVersion by mutableStateOf(0)
    val hits: List<Hit> by derivedStateOf {
        frecencyVersion.let {} // frecency isn't snapshot state: track its changes (review M7)
        val pool = searchable(entries.filter { it.id !in hidden } + fileEntries, searchKinds)
        val kp = if (SearchKind.KEEPASS in searchKinds) keepassSearch(query) else null
        val h = listOfNotNull(kp?.let { Hit(it, emptyList()) }) + rank(query, pool, frecency.scores())
        if (h.isEmpty() && query.isNotBlank()) listOf(Hit(fallback(query), emptyList())) else h
    }

    fun start() {
        if (started) return
        started = true
        apps.start()
        scope.launch {
            combine(apps.apps, apps.shortcuts) { a, s -> a + s }.collect { list -> rebuild(list) }
        }
        scope.launch {
            repo.snapshot.collect { s ->
                hintList = capHints(hints(s, fleet))
                waking = nixconf.moss.model.stillWaking(s, fleet, waking)
                deviceList = devices(s, fleet, waking)
                checkedAt = s.routes?.at?.let { DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).format(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault())) }
            }
        }
        scope.launch {
            TermuxResults.flow.collect { r ->
                val label = entries.firstOrNull { it.id == r.id }?.label ?: "Command"
                showSnack(if (r.ok) "$label: done" else "$label: ${r.problem}", error = !r.ok)
            }
        }
    }

    private var lastApps: List<Entry> = emptyList()

    private fun rebuild(list: List<Entry> = lastApps) {
        lastApps = list
        entries = list.map { e -> if (e is AppEntry) e.copy(alias = aliases[e.id]) else e } +
            commands(fleet) + ownSettings + pageCommands +
            fleet.hosts.filter { "phone" !in it.roles }.map { HostEntry(it.name, it.roles.firstOrNull().orEmpty()) }
    }

    /** Home became visible: clock, home role, apps if they changed meanwhile, then a status pull. */
    fun onShown() {
        updateClock()
        refreshAmbient(net = true)
        val wasHome = isHome
        isHome = context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) ?: true
        // Shortcuts are readable only by the home app: reload them when that changes (review I3).
        if (isHome != wasHome) apps.refreshNow() else apps.onShown()
        repo.tick()
        scope.launch { repo.refresh() }
        if (background == Background.DAILY) {
            scope.launch {
                if (withContext(Dispatchers.IO) { wallpapers.refreshDaily() }) wallpaperVersion++
            }
        }
    }

    /** Home left (Back to another app, screen off): next time it opens quiet (audit F26). */
    fun onHidden() {
        apps.onHidden()
        query = ""
        searching = false
        sheet = false
        daySheetOpen = false
        hostMenu = null
        armed = null
        wakeJob?.cancel() // the next onShown refresh picks the wake up again
    }

    fun updateClock() {
        val now = LocalDateTime.now()
        clock = if (showClock(now, prefs.clock)) {
            // One locale for both, so the digits match (audit F33).
            DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()).format(now) to
                DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(now)
        } else {
            null
        }
        recomputeAmbient()
    }

    // ---- ambient: weather, sun, diary, memories, calendar, alarm (design/moss-ambient) ----

    private fun loadWeather(): Weather? {
        val body = prefs.forecastBody ?: return null
        val w = parseForecast(body, prefs.weatherAt) ?: return null
        return w.copy(air = prefs.airBody?.let(::parseAir).orEmpty())
    }

    /**
     * Reads what's on the phone (Grove's state, the calendar, the next alarm) and, when [net]
     * (home just showed), fetches weather if the cache is older than an hour and today's
     * memories once a day. Never in the background: only from onShown.
     */
    fun refreshAmbient(net: Boolean) {
        ambientJob?.cancel()
        ambientJob = scope.launch {
            val now = LocalDateTime.now()
            withContext(Dispatchers.IO) {
                diary = runCatching { readDiary(context.contentResolver) }.getOrNull()
                events = runCatching { todaysEvents(readCalendarRows(context, now), now, prefs.calendarsOff) }.getOrDefault(emptyList())
                alarm = runCatching { readNextAlarm(context) }.getOrNull()
            }
            recomputeAmbient()
            if (!net) return@launch
            val p = place
            val t = System.currentTimeMillis()
            if (p != null && t - prefs.weatherAt > WEATHER_TTL_MS) {
                val f = get(http, forecastUrl(p), timeoutSeconds = 6)
                if (f != null && parseForecast(f, t) != null) {
                    val a = get(http, airUrl(p), timeoutSeconds = 6)
                    prefs.forecastBody = f
                    if (a != null) prefs.airBody = a
                    prefs.weatherAt = t
                    weather = loadWeather()
                }
            }
            val key = prefs.immichKey
            val today = dayOf(now)
            val cached = prefs.memories
            if (key.isNotEmpty() && cached?.first != today.toEpochDay()) {
                anyUrl("immich")?.let { base ->
                    get(http, memoriesUrl(base, now.toLocalDate()), mapOf("x-api-key" to key), timeoutSeconds = 6)?.let(::parseMemories)?.let {
                        prefs.memories = today.toEpochDay() to it
                    }
                }
            }
            memories = prefs.memories?.takeIf { it.first == today.toEpochDay() }?.second.orEmpty()
            recomputeAmbient()
        }
    }

    private fun freshWeather(nowMs: Long) = weather?.takeIf { nowMs - it.fetchedAt <= WEATHER_STALE_MS }

    fun recomputeAmbient() {
        val now = LocalDateTime.now()
        val nowMs = System.currentTimeMillis()
        val p = place
        val sun = p?.let { sunTimes(now.toLocalDate(), it.lat, it.lon, java.time.ZoneId.systemDefault()) }
        val w = freshWeather(nowMs)
        val notes = w?.let { notables(it, now) }.orEmpty()
        memories = prefs.memories?.takeIf { it.first == dayOf(now).toEpochDay() }?.second.orEmpty()
        human = humanLine(now, weatherOnHome, notes, diary, memories, prefs.resting, prefs.memoryDone)
        suffix = clockSuffix(now, nextEvent(events, now), alarm, sun)
        clockWeather = if (weatherOnHome == WeatherOnHome.CLOCK) w?.let(::nowWords) else null
        sunTone = if (sunPaper && p != null) sunTone(now, sun) else SunTone.DAY
        if (daySheetOpen) dayLines = daySheet(now, w, p != null, sun, events, alarm, diary, memories)
    }

    /** Typed `w` and `sun`: an answer inline above the results (ideas I2, I3); Go still opens the selected row. */
    fun answerFor(q: String): String? {
        val now = LocalDateTime.now()
        return when (q.trim().lowercase(Locale.ROOT)) {
            "w" -> weatherLine(weather, now, System.currentTimeMillis(), place != null)
            "sun" -> place?.let { sunLine(sunTimes(now.toLocalDate(), it.lat, it.lon, java.time.ZoneId.systemDefault())) } ?: "sun times: set a city in Moss settings"
            else -> null
        }
    }

    fun openDay() {
        query = ""
        searching = false
        sheet = false
        daySheetOpen = true
        recomputeAmbient()
    }

    fun closeDay() {
        daySheetOpen = false
    }

    /** Tap on the human line: it acts, then it's done. */
    fun tapHuman() {
        val h = human ?: return
        when (h.kind) {
            HumanKind.DIARY -> entries.firstOrNull { it.alias == "d" }?.let(::open)
            HumanKind.MEMORY -> {
                prefs.memoryDone = dayOf(LocalDateTime.now())
                if (launch(context, CommandSpec.App(IMMICH_APP)) != LaunchResult.Ok) entries.firstOrNull { it.alias == "photos" }?.let(::open)
                recomputeAmbient()
            }
            HumanKind.WEATHER -> openDay()
        }
    }

    /** Swipe on the human line: "not today" (memories rest a week), with Undo. */
    fun restHuman() {
        val h = human ?: return
        val before = prefs.resting
        prefs.resting = before + (h.kind to restUntil(h.kind, LocalDateTime.now()))
        recomputeAmbient()
        showSnack(if (h.kind == HumanKind.MEMORY) "Not this week" else "Not today", action = "Undo") {
            prefs.resting = before
            recomputeAmbient()
        }
    }

    /** Settings: a city name (looked up once at Open-Meteo) or "lat, lon"; blank turns weather off. */
    fun setPlace(text: String) {
        val t = text.trim()
        if (t.isEmpty()) {
            prefs.place = null
            place = null
            weather = null
            recomputeAmbient()
            return
        }
        parseCoordinates(t)?.let { (lat, lon) ->
            return usePlace(Place(String.format(Locale.ROOT, "%.1f, %.1f", lat, lon), lat, lon))
        }
        scope.launch {
            val found = get(http, geocodeUrl(t), timeoutSeconds = 6)?.let(::parseGeocode)
            if (found == null) showSnack("Couldn't find $t: try \"lat, lon\"", error = true) else usePlace(found)
        }
    }

    private fun usePlace(p: Place) {
        prefs.place = p
        place = prefs.place
        weather = null
        showSnack("Weather and sun for ${p.name}")
        refreshAmbient(net = true)
    }

    fun chooseWeatherOnHome(m: WeatherOnHome) {
        weatherOnHome = m
        prefs.weatherOnHome = m
        recomputeAmbient()
    }

    /** Agent notifications (AgentPushService): the Settings toggle. */
    var agentPushes by mutableStateOf(prefs.agentPushes)
        private set

    fun chooseAgentPushes(on: Boolean) {
        agentPushes = on
        prefs.agentPushes = on
        if (on) AgentPushService.start(context) else AgentPushService.stop(context)
    }

    fun batteryExempt() = AgentPushService.batteryExempt(context)

    /** Asks to lift battery optimisation; once lifted, app info (HyperOS's Autostart lives there). */
    fun askBatteryExempt() {
        if (batteryExempt()) {
            openAppDetails()
        } else {
            try {
                context.startActivity(AgentPushService.batteryIntent(context))
            } catch (_: ActivityNotFoundException) {
                openSystem(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }
        }
    }

    fun chooseSunPaper(on: Boolean) {
        sunPaper = on
        prefs.sunPaper = on
        recomputeAmbient()
    }

    fun setImmichKey(k: String) {
        prefs.immichKey = k
        prefs.memories = null
    }

    /** What Grove shares, for Settings: null = Grove absent or signed with another key. */
    /** The visible calendars (both profiles) for Settings; empty without the permission. */
    fun calendars(): List<CalendarInfo> = runCatching { readCalendars(context) }.getOrDefault(emptyList())

    fun setCalendarOn(key: String, on: Boolean) {
        prefs.calendarsOff = if (on) prefs.calendarsOff - key else prefs.calendarsOff + key
        refreshAmbient(net = false)
    }

    fun diaryStatus(): DiaryState? = runCatching { readDiary(context.contentResolver) }.getOrNull()

    /** Home pressed while home shows: back to the quiet page. */
    fun reset() {
        onHidden()
        page = Page.Home
    }

    fun updateQuery(q: String) {
        query = q
        armed = null
    }

    fun openSheet(host: String? = null) {
        query = ""
        searching = false
        sheet = true
        hostMenu = host
        checking = true
        scope.launch {
            repo.refresh(force = true)
            checking = false
        }
    }

    fun closeSheet() {
        sheet = false
        hostMenu = null
    }

    fun open(e: Entry) {
        if (needsConfirm(e) && armed != e.id) {
            armed = e.id
            showSnack("Go again: ${e.label}")
            return
        }
        armed = null
        if (e.id != "cmd:?web") {
            frecency.record(e.id)
            prefs.frecency = frecency.toJson()
            frecencyVersion++
        }
        var leaveSearch = true
        when (e) {
            is AppEntry -> runCatching { apps.launch(e) }.onFailure { showSnack("Can't open ${e.label}", error = true) }
            is ShortcutEntry -> runCatching { apps.launch(e) }.onFailure { showSnack("Can't open ${e.label}", error = true) }
            is FileEntry -> openFile(e)
            is HostEntry -> {
                openSheet(e.name)
                leaveSearch = false
            }
            is CommandEntry -> when {
                e === ownSettings -> page = Page.Settings
                e.alias == "apps" -> page = Page.Apps
                e.alias == "help" -> page = Page.Help
                e.alias == "dev" -> {
                    openSheet()
                    leaveSearch = false
                }
                e.alias == "n" -> expandNotifications()
                e.alias == "sun" -> sun()
                e.alias == "day" || e.alias == "w" || e.alias == "cal" -> {
                    openDay()
                    leaveSearch = false
                }
                (e.isRemote || e.spec is CommandSpec.Wake) && repo.snapshot.value.vpnUp == false -> showSnack("Tailnet off: not sent", error = true)
                e.spec is CommandSpec.Wake -> {
                    wake(e.spec)
                    leaveSearch = false
                }
                else -> when (val r = launch(context, e.spec, resultId = e.id)) {
                    LaunchResult.Ok -> if (e.isRemote) showSnack("Sending: ${e.label}…")
                    is LaunchResult.Missing -> showSnack("${appName(r.pkg) ?: e.label} is not installed", error = true)
                    is LaunchResult.NeedsSetup -> {
                        showSnack(
                            if (r.what == Setup.TERMUX_PERMISSION) "Allow Moss to run commands in Termux" else "Couldn't start Termux: open it once, then try again",
                            action = "Settings",
                            error = true,
                        ) { page = Page.Settings }
                    }
                }
            }
        }
        if (leaveSearch) {
            query = ""
            searching = false
        }
    }

    // ---- drawer, swipes, brightness, search kinds (design/moss-drawer) ----

    /** Swipe down on home: the notification shade. */
    fun swipeDown() = expandNotifications()

    /** The drawer opened: re-walk picked folders when file search is on and the index is old. */
    fun onDrawerOpened() {
        if (SearchKind.FILES !in searchKinds || fileFolders.isEmpty()) return
        val now = System.currentTimeMillis()
        if (!files.stale(now)) return
        scope.launch { fileEntries = files.index(fileFolders.map(Uri::parse), now) }
    }

    fun setSearchKind(k: SearchKind, on: Boolean) {
        if (k == SearchKind.APPS) return
        searchKinds = if (on) searchKinds + k else searchKinds - k
        prefs.searchKinds = searchKinds
        if (k == SearchKind.FILES && !on) fileEntries = emptyList()
    }

    fun addFolder(uri: Uri) {
        runCatching { files.keep(uri) }.onFailure {
            showSnack("Couldn't keep access to that folder", error = true)
            return
        }
        if (uri.toString() in fileFolders) return
        fileFolders = fileFolders + uri.toString()
        prefs.fileFolders = fileFolders
        scope.launch { fileEntries = files.index(fileFolders.map(Uri::parse), System.currentTimeMillis()) }
    }

    fun removeFolder(uri: String) {
        files.release(Uri.parse(uri))
        fileFolders = fileFolders - uri
        prefs.fileFolders = fileFolders
        scope.launch { fileEntries = files.index(fileFolders.map(Uri::parse), System.currentTimeMillis()) }
    }

    fun folderName(uri: String) = files.folderName(Uri.parse(uri))

    private fun openFile(e: FileEntry) {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(e.uri), e.mime ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (ex: ActivityNotFoundException) {
            showSnack("No app opens ${e.label}", error = true)
        } catch (ex: SecurityException) {
            showSnack("Moss lost access to that folder", action = "Settings", error = true) { page = Page.Settings }
        }
    }

    private var brightnessJob: Job? = null
    /** The level before `sun` went to max, for the second `sun`. */
    private var beforeSun: Float? = null

    private fun askBrightness() = showSnack("Allow Moss to change brightness", action = "Allow", error = true) {
        openSystem(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
    }

    /** Two fingers went down: the level they start from, or null (no permission: Moss asks). */
    fun brightnessBegin(): Float? {
        if (!brightness.canWrite()) {
            askBrightness()
            return null
        }
        brightnessJob?.cancel()
        return brightness.level().also { showBrightness(it, nixconf.moss.model.brightnessLabel(it)) }
    }

    fun brightnessTo(level: Float) {
        if (brightness.set(level)) showBrightness(level, nixconf.moss.model.brightnessLabel(level))
    }

    /** Fingers lifted: the rail fades shortly after. */
    fun brightnessEnd() {
        brightnessJob?.cancel()
        brightnessJob = scope.launch {
            delay(700)
            brightnessShown = null
        }
    }

    /** Two-finger double tap: auto-brightness back on. */
    fun brightnessAuto() {
        if (!brightness.canWrite()) return askBrightness()
        if (brightness.auto()) {
            showBrightness(brightness.level(), "Brightness auto")
            brightnessEnd()
        }
    }

    /** `sun`: max; again (while at max) back to where it was. */
    private fun sun() {
        if (!brightness.canWrite()) return askBrightness()
        val now = brightness.level()
        val target = beforeSun?.takeIf { now >= 0.995f } ?: 1f
        beforeSun = if (target >= 1f) now else null
        brightnessTo(target)
        brightnessEnd()
    }

    /** Settings: the system slider is at full; take its value as the top. */
    fun learnBrightnessTop() {
        if (brightness.learn()) showSnack("Brightness top: ${brightness.max}") else showSnack("Couldn't read the brightness", error = true)
    }

    private fun showBrightness(level: Float, text: String) {
        brightnessShown = level
        brightnessText = text
    }

    /** Tap on a hint: the device sheet (audit F6). */
    fun tapHint() = openSheet()

    /** Long-press on a hint: what it's about (spec §5.3). */
    fun openHint(h: Hint) {
        when (h.key) {
            HintKey.AGENTS -> (url("butternut", "t3") ?: anyUrl("t3"))?.let { launch(context, CommandSpec.Url(it)) }
            HintKey.SYNC -> launch(context, CommandSpec.App("com.github.catfriend1.syncthingandroid"))
            HintKey.TAILNET -> launch(context, CommandSpec.App("com.tailscale.ipn"))
            else -> openSheet()
        }
    }

    /** Tap on the clock: alarms (audit F35). */
    fun openClock() = openSystem(AlarmClock.ACTION_SHOW_ALARMS)

    /** A drawn stroke; true when it matched and opened something (the canvas ticks). */
    fun onStroke(points: List<Pt>, density: Float): Boolean {
        val m = recognizer.recognise(points, density) ?: return false
        val b = bindings.firstOrNull { it.gestureName == m.name } ?: return false
        val target = resolve(b, byId) ?: run {
            showSnack("That gesture's app is gone", action = "Gestures") { page = Page.Gestures }
            return false
        }
        if (gestureFeedback.showsName) plate = target.label
        open(target)
        return true
    }

    fun setFeedback(f: GestureFeedback) {
        gestureFeedback = f
        prefs.gestureFeedback = f
    }

    fun chooseBackground(b: Background) {
        background = b
        prefs.background = b
        if (b == Background.DAILY) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { wallpapers.refreshDaily(force = true) }
                if (ok) wallpaperVersion++ else if (!wallpapers.dailyFile.exists()) showSnack("No open-licence picture today: paper for now")
            }
        }
    }

    /** A picked photo, tone-mapped into the paper band and kept. */
    fun setOwnImage(uri: Uri) {
        scope.launch {
            if (withContext(Dispatchers.IO) { wallpapers.importOwn(uri) }) {
                wallpaperVersion++
                background = Background.OWN
                prefs.background = Background.OWN
            } else {
                showSnack("Couldn't read that image", error = true)
            }
        }
    }

    fun matchSystemWallpaper() {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { wallpapers.matchSystemWallpaper() }
            showSnack(if (ok) "Home-screen system wallpaper set to paper" else "Couldn't set the wallpaper", error = !ok)
        }
    }

    // ---- home and hidden (design/moss decision 6B + 6C) ----

    val isFull get() = favourites(favouriteIds, byId.keys).size >= 6

    fun toggleFavourite(id: String) {
        val wasOn = id in favouriteIds
        val before = favouriteIds
        val next = nixconf.moss.model.toggleFavourite(favouriteIds, id, byId.keys)
        if (next == null) {
            showSnack("Home holds six: remove one first", action = "Apps") { page = Page.Apps }
            return
        }
        setFavourites(next)
        if (wasOn) showSnack("Removed from home", action = "Undo") { setFavourites(before) }
    }

    /** Puts [id] on home in place of [old] (a full home's "Replace…"). */
    fun replaceFavourite(old: String, id: String) {
        val before = favouriteIds
        setFavourites(favouriteIds.map { if (it == old) id else it })
        showSnack("Replaced ${byId[old]?.label ?: "it"}", action = "Undo") { setFavourites(before) }
    }

    private fun setFavourites(list: List<String>) {
        favouriteIds = list
        prefs.favourites = list
    }

    fun moveFavourite(id: String, by: Int) {
        val i = favouriteIds.indexOf(id)
        val j = i + by
        if (i < 0 || j < 0 || j >= favouriteIds.size) return
        setFavourites(favouriteIds.toMutableList().apply { add(j, removeAt(i)) })
    }

    fun hide(id: String) {
        val beforeHidden = hidden
        val beforeFav = favouriteIds
        hidden = hidden + id
        prefs.hidden = hidden
        if (id in favouriteIds) setFavourites(favouriteIds - id)
        showSnack("Hidden: ${byId[id]?.label ?: "app"}", action = "Undo") {
            hidden = beforeHidden
            prefs.hidden = hidden
            setFavourites(beforeFav)
        }
    }

    fun unhide(id: String) {
        hidden = hidden - id
        prefs.hidden = hidden
    }

    fun setAlias(id: String, alias: String?) {
        aliases = if (alias.isNullOrBlank()) aliases - id else aliases + (id to alias.trim().lowercase(Locale.ROOT))
        prefs.aliases = aliases
        rebuild()
    }

    /** System app info for an app (audit F9). */
    fun appInfo(e: Entry) {
        val pkg = (e as? AppEntry)?.pkg ?: (e as? ShortcutEntry)?.pkg ?: return
        val cls = (e as? AppEntry)?.id?.substringAfter('/')
        try {
            if (cls != null) {
                context.getSystemService(LauncherApps::class.java)
                    .startAppDetailsActivity(android.content.ComponentName(pkg, cls), Process.myUserHandle(), null, null)
            } else {
                openSystem(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
            }
        } catch (ex: Exception) {
            openSystem(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        }
    }

    fun actionsFor(host: String) = nixconf.moss.model.hostActions(fleet, host, asleep = deviceList.any { it.name == host && it.asleep })

    /**
     * Asks butternut to wake [w]'s host; the row says "waking…" and /routes is re-read every
     * 10 s until the host shows up or the window passes ("didn't wake"). Not sent: a snack.
     */
    private fun wake(w: CommandSpec.Wake) {
        hostMenu = null
        waking = waking + (w.host to System.currentTimeMillis())
        deviceList = devices(repo.snapshot.value, fleet, waking)
        wakeJob?.cancel()
        wakeJob = scope.launch {
            if (!nixconf.core.fleet.postWake(http, w.url)) {
                waking = waking - w.host
                deviceList = devices(repo.snapshot.value, fleet, waking)
                showSnack("${w.host}: wake not sent", error = true)
                return@launch
            }
            val since = waking[w.host] ?: return@launch
            while (w.host in waking && System.currentTimeMillis() - since <= nixconf.moss.model.WAKE_WINDOW_MS) {
                delay(10_000)
                repo.refresh(force = true)
            }
        }
    }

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
        val before = bindings
        bindings = bindings.filter { it.gestureName != name }
        prefs.bindings = bindings
        recognizer = Recognizer(templatesOf(bindings))
        showSnack("Gesture removed", action = "Undo") {
            bindings = before
            prefs.bindings = before
            recognizer = Recognizer(templatesOf(before))
        }
    }

    /** The binding a new shape would collide with, if any (audit F28). */
    fun clashWith(sample: List<Pt>, density: Float): Entry? =
        recognizer.recognise(sample, density)?.let { m -> bindings.firstOrNull { it.gestureName == m.name } }?.let { byId[it.targetId] }

    fun entryFor(id: String): Entry? = byId[id]

    fun showSnack(text: String, action: String? = null, error: Boolean = false, onAction: () -> Unit = {}) {
        snackJob?.cancel()
        snack = Snack(text, action, error, onAction)
        snackJob = scope.launch {
            delay(5_000)
            snack = null
        }
    }

    fun dismissSnack() {
        snackJob?.cancel()
        snack = null
    }

    @SuppressLint("WrongConstant")
    private fun expandNotifications() {
        try {
            val sb = context.getSystemService("statusbar")
            sb?.javaClass?.getMethod("expandNotificationsPanel")?.invoke(sb)
        } catch (e: Exception) {
            showSnack("Can't open notifications from here", error = true)
        }
    }

    fun openSystem(action: String, data: Uri? = null) {
        try {
            context.startActivity(Intent(action, data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            showSnack("Not available on this phone", error = true)
        }
    }

    // ---- double tap to lock, through the Moss Lock companion ----

    fun lockState(): nixconf.moss.model.LockState {
        val installed = listOf(nixconf.moss.model.LOCK_PKG, nixconf.moss.model.LOCK_PKG + ".alpha").filter { pkg ->
            try {
                context.packageManager.getPackageInfo(pkg, 0)
                true
            } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
                false
            }
        }.toSet()
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        return nixconf.moss.model.lockState(nixconf.moss.model.companionFor(installed), enabled)
    }

    /** Double tap on the empty middle: lock through Moss Lock, or say what's missing. */
    fun lock() {
        when (lockState()) {
            nixconf.moss.model.LockState.READY -> {
                val installed = listOf(nixconf.moss.model.LOCK_PKG, nixconf.moss.model.LOCK_PKG + ".alpha")
                val pkg = installed.first { p -> runCatching { context.packageManager.getPackageInfo(p, 0) }.isSuccess }
                val intent = Intent(nixconf.moss.model.LOCK_ACTION).setPackage(pkg)
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    // Moss Lock accepts the request only from Moss: share who's asking.
                    val opts = android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true)
                    context.sendBroadcast(intent, null, opts.toBundle())
                } else {
                    context.sendBroadcast(intent)
                }
            }
            nixconf.moss.model.LockState.OFF -> showSnack("Turn on \"Moss: lock on double tap\"", action = "Accessibility") {
                openSystem(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            }
            nixconf.moss.model.LockState.MISSING -> showSnack("Double tap locks with Moss Lock installed", action = "How") { page = Page.Settings }
        }
    }

    fun openAppDetails() = openSystem(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
}

/** Immich's Android app: the memory line opens it, else the `photos` page. */
const val IMMICH_APP = "app.alextran.immich"

/** The process-wide model: the launcher's process outlives its activity (audit F27). */
object MossState {
    @Volatile
    private var model: HomeModel? = null

    fun get(context: Context): HomeModel = model ?: synchronized(this) {
        model ?: HomeModel(context.applicationContext, MainScope()).also { model = it }
    }
}
