package nixconf.moss.model

/** How a command launches (spec §5.4); Launch.kt turns it into an intent. */
sealed interface CommandSpec {
    /** A Termux session running [args] (args[0] is the program under $PREFIX/bin). */
    data class Termux(val args: List<String>, val label: String) : CommandSpec

    data class Url(val url: String) : CommandSpec

    /** The clipboard's text shared to [pkg] (KDE Connect's device picker). */
    data class ShareText(val pkg: String) : CommandSpec

    data class Shortcut(val pkg: String, val id: String) : CommandSpec

    data class App(val pkg: String) : CommandSpec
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
    out += CommandEntry("d", "Grove: record", CommandSpec.Shortcut(GROVE, "record"))
    out += CommandEntry("kp", "KeePassDX", CommandSpec.App(KEEPASSDX))
    out += CommandEntry("ph", "Clipboard to butternut", CommandSpec.ShareText(KDE_CONNECT))
    out += CommandEntry("play", "Play/pause on butternut", CommandSpec.App(KDE_CONNECT))
    return out
}

/** Services that are machine endpoints, not pages to open. */
private val NOT_PAGES = setOf("routes", "battery", "llama")

/** A device sheet row's actions (spec §5.6): its ssh, then its web pages. */
fun hostActions(fleet: nixconf.core.fleet.Fleet, host: String): List<CommandEntry> {
    val h = fleet.hosts.firstOrNull { it.name == host } ?: return emptyList()
    if ("phone" in h.roles) return emptyList()
    val all = commands(fleet)
    val ssh = all.filter { (it.spec as? CommandSpec.Termux)?.args?.lastOrNull() == h.tailnetName }
    val pages = h.services.filter { it.name !in NOT_PAGES }.mapNotNull { s ->
        all.firstOrNull { (it.spec as? CommandSpec.Url)?.url == s.url } ?: CommandEntry("${host}:${s.name}", s.name, CommandSpec.Url(s.url))
    }
    return ssh + pages
}
