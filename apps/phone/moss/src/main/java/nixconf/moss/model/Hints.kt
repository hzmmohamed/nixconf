package nixconf.moss.model

import nixconf.core.fleet.Fleet

/** Display order, top to bottom: a hint appearing never reorders the others. */
enum class HintKey { DATA, TAILNET, ROUTE, BATTERY, WAITING, DOWN, SYNC, SERVER }

/** One quiet line: [strong] (a host or a count, drawn medium) then [text]. */
data class Hint(val key: HintKey, val strong: String?, val text: String, val tone: Tone)

/** The hints worth showing now (spec §5.3); empty when nothing matters. */
fun hints(s: Snapshot, fleet: Fleet): List<Hint> {
    val out = ArrayList<Hint>()
    val r = s.freshRoutes
    val host = routesHost(s, fleet)
    r?.you?.gbToday?.let { out += Hint(HintKey.DATA, null, dataText(it), dataTone(r.verdict)) }
    if (s.vpnUp == false) out += Hint(HintKey.TAILNET, null, "tailnet off", Tone.ERROR)
    when (r?.you?.route) {
        "relay" -> out += Hint(HintKey.ROUTE, host, " relay", Tone.WARNING)
        "internet" -> out += Hint(HintKey.ROUTE, host, " net", Tone.WARNING)
    }
    s.fresh(s.battery)?.takeIf { !it.onAc }?.let {
        out += Hint(HintKey.BATTERY, host, it.percent?.let { p -> " on battery $p%" } ?: " on battery", Tone.ERROR)
    }
    r?.waiting?.takeIf { it > 0 }?.let { out += Hint(HintKey.WAITING, "$it", " waiting", Tone.WARNING) }
    if (r != null) {
        val online = r.peers.map { it.name }.toSet()
        fleet.hosts.filter { it.alwaysOn && it.name != host && it.tailnetName !in online }
            .forEach { out += Hint(HintKey.DOWN, it.name, " down", Tone.WARNING) }
    }
    if (s.fresh(s.syncBehind) == true) out += Hint(HintKey.SYNC, null, "sync behind", Tone.WARNING)
    if (r?.serverMode == true) out += Hint(HintKey.SERVER, null, "server mode", Tone.MUTED)
    return out
}
