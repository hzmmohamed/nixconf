package nixconf.moss.model

/** How a command launches (spec §5.4); Launch.kt turns it into an intent. */
sealed interface CommandSpec {
    /**
     * Termux running [args] (args[0] is the program under $PREFIX/bin): a new session in front,
     * or with [background] no terminal at all (remote actions over ssh).
     */
    data class Termux(val args: List<String>, val label: String, val background: Boolean = false) : CommandSpec

    data class Url(val url: String) : CommandSpec

    /** The clipboard's text shared to [pkg] (KDE Connect's device picker). */
    data class ShareText(val pkg: String) : CommandSpec

    data class Shortcut(val pkg: String, val id: String) : CommandSpec

    data class App(val pkg: String) : CommandSpec

    /** [text] shared to [pkg] (KeePassDX searches its entries for shared text). */
    data class SendText(val pkg: String, val text: String) : CommandSpec

    /** The default browser's web search (ACTION_WEB_SEARCH). */
    data class WebSearch(val query: String) : CommandSpec

    /** butternut's POST /wake/<host> (HomeModel sends it; no intent). */
    data class Wake(val host: String, val url: String) : CommandSpec
}

/** Runs out of sight on another machine: matched by alias only (audit F1). */
val Entry.isRemote: Boolean get() = this is CommandEntry && (spec as? CommandSpec.Termux)?.background == true

/** Remote actions with a cost if fired by accident: the first Go arms, the second sends. */
fun needsConfirm(e: Entry): Boolean = e is CommandEntry && e.alias in setOf("server b", "fern up", "fern down")

/** The faint word at a result's end. */
fun kindLabel(e: Entry): String = when {
    e.isRemote -> "runs on " + ((e as CommandEntry).spec as CommandSpec.Termux).args.let { a -> a[a.size - 2] }
    e is ShortcutEntry && e.appLabel.isNotEmpty() -> e.appLabel
    e is FileEntry -> e.folder
    else -> when (e.kind) {
        Kind.APP -> "app"
        Kind.COMMAND -> "command"
        Kind.HOST -> "device"
        Kind.SHORTCUT -> "shortcut"
        Kind.FILE -> "file"
    }
}

/** The Go target when nothing matches (audit F16). */
fun fallback(query: String) = CommandEntry("?web", "Search the web for \"${query.trim()}\"", CommandSpec.WebSearch(query.trim()))

/**
 * `kp <words>` (decision 14B): KeePassDX searching for the words. Moss only hands them over (a
 * text share to KeePassDX's exported "share to search" activity); it never opens the vault.
 */
fun keepassSearch(query: String): CommandEntry? {
    val words = Regex("^kp\\s+(.+)$").find(query.trim())?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return CommandEntry("?kp", "KeePassDX: search \u201c$words\u201d", CommandSpec.SendText(KEEPASSDX, words))
}

const val GROVE = "nixconf.grove"
const val KDE_CONNECT = "org.kde.kdeconnect_tp"
const val KEEPASSDX = "com.kunzisoft.keepass.free"

/**
 * The built-in commands (spec §5.4), from the fleet: `ssh <letter>` for every host but the
 * phone (the full name when two share a letter), web links for the services the registry
 * lists, and the fixed app commands. A service missing from the fleet gives no command.
 */
fun commands(fleet: nixconf.core.fleet.Fleet): List<CommandEntry> {
    val out = ArrayList<CommandEntry>()
    val hosts = fleet.hosts.filter { "phone" !in it.roles }
    val letters = hosts.groupBy { it.name.first() }
    for (h in hosts.sortedBy { it.name }) {
        val key = if (letters[h.name.first()]!!.size == 1) h.name.first().toString() else h.name
        out += CommandEntry("ssh $key", "ssh ${h.name}", CommandSpec.Termux(listOf("ssh", "-p", fleet.sshPort.toString(), h.tailnetName), "ssh ${h.name}"))
    }
    fun link(alias: String, label: String, service: String) {
        val url = fleet.hosts.firstNotNullOfOrNull { h -> h.services.firstOrNull { it.name == service }?.url } ?: return
        out += CommandEntry(alias, label, CommandSpec.Url(url))
    }
    link("t3", "T3 Code", "t3")
    link("photos", "Photos (Immich)", "immich")
    link("chat", "LibreChat", "librechat")
    link("graf", "Grafana", "grafana")
    link("jf", "Jellyfin", "jellyfin")
    link("seerr", "Seerr: request films and shows", "seerr")
    link("sonarr", "Sonarr (shows)", "sonarr")
    link("radarr", "Radarr (films)", "radarr")
    link("lidarr", "Lidarr (music)", "lidarr")
    link("prowlarr", "Prowlarr (indexers)", "prowlarr")
    link("bazarr", "Bazarr (subtitles)", "bazarr")
    link("tr", "Transmission", "transmission")
    out += CommandEntry("d", "Grove: record", CommandSpec.Shortcut(GROVE, "record"))
    out += CommandEntry("kp", "KeePassDX", CommandSpec.App(KEEPASSDX))
    out += CommandEntry("ph", "Clipboard to butternut", CommandSpec.ShareText(KDE_CONNECT))
    out += remoteActions(fleet)
    return out
}

/** Services that are machine endpoints, not pages to open. */
private val NOT_PAGES = setOf("routes", "battery", "llama")

/**
 * A device sheet row's actions (spec §5.6): its ssh, then its web pages; first `wake <host>`
 * when it's [asleep] and wakeable (a MAC in the registry) and butternut's routes server is known.
 */
fun hostActions(fleet: nixconf.core.fleet.Fleet, host: String, asleep: Boolean = false): List<CommandEntry> {
    val h = fleet.hosts.firstOrNull { it.name == host } ?: return emptyList()
    if ("phone" in h.roles) return emptyList()
    val wake = if (asleep && h.wakeable) {
        fleet.hosts.firstNotNullOfOrNull { b -> b.services.firstOrNull { it.name == "routes" }?.url }
            ?.let { nixconf.core.fleet.wakeUrl(it, h.name) }
            ?.let { CommandEntry("wake ${h.name}", "wake ${h.name}", CommandSpec.Wake(h.name, it)) }
    } else null
    val all = commands(fleet)
    val ssh = all.filter { (it.spec as? CommandSpec.Termux)?.args?.lastOrNull() == h.tailnetName }
    val pages = h.services.filter { it.name !in NOT_PAGES }.mapNotNull { s ->
        all.firstOrNull { (it.spec as? CommandSpec.Url)?.url == s.url } ?: CommandEntry("${host}:${s.name}", s.name, CommandSpec.Url(s.url))
    }
    val remote = if (h.services.any { it.name == "routes" }) all.filter { c ->
        (c.spec as? CommandSpec.Termux)?.let { it.background && h.tailnetName in it.args } == true
    } else emptyList()
    return listOfNotNull(wake) + ssh + remote + pages
}

/**
 * Actions run on butternut over ssh, in the background (no terminal): caffeine, server mode,
 * play/pause, and fern's `cloud-box up|down`. ssh's own key auth is the access control; BatchMode
 * fails fast instead of prompting. Only when the fleet has the host (and fern for fern's).
 */
private fun remoteActions(fleet: nixconf.core.fleet.Fleet): List<CommandEntry> {
    val b = fleet.hosts.firstOrNull { h -> h.services.any { it.name == "routes" } } ?: fleet.hosts.firstOrNull { it.name == "butternut" } ?: return emptyList()
    fun on(alias: String, label: String, cmd: String) = CommandEntry(
        alias, label,
        CommandSpec.Termux(
            listOf("ssh", "-p", fleet.sshPort.toString(), "-o", "BatchMode=yes", "-o", "ConnectTimeout=5", b.tailnetName, cmd),
            cmd, background = true,
        ),
    )
    val out = mutableListOf(
        on("caffeine b", "Caffeine on ${b.name}, 1 h", "caffeine on 1h"),
        on("caffeine off", "Caffeine off on ${b.name}", "caffeine off"),
        on("server b", "Server mode on ${b.name}: toggle", "server-mode toggle"),
        // playerctl needs the session bus, which a non-interactive ssh login doesn't export.
        on("play b", "Play/pause on ${b.name}", "DBUS_SESSION_BUS_ADDRESS=unix:path=\$XDG_RUNTIME_DIR/bus playerctl play-pause"),
    )
    if (fleet.hosts.any { it.name == "fern" }) {
        out += on("fern up", "Start fern (cloud agent host)", "cloud-box up")
        out += on("fern down", "Stop fern", "cloud-box down")
    }
    return out
}
