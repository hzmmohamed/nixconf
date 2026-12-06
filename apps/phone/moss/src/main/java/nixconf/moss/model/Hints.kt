package nixconf.moss.model

import nixconf.core.fleet.Fleet

/** Display order, top to bottom: a hint appearing never reorders the others. */
enum class HintKey { DATA, TAILNET, ROUTE, BATTERY, AGENTS, DOWN, SYNC, SERVER, MORE }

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
    agentsLine(r?.working ?: 0, r?.waiting ?: 0, waitAge(r?.waitingSince, s.now))?.let { (text, tone) -> out += Hint(HintKey.AGENTS, "T3", " $text", tone) }
    if (r == null && s.vpnUp == true && s.routesFailedAt != null) {
        out += Hint(HintKey.DOWN, host, " unreachable", Tone.WARNING)
    }
    if (r != null) {
        val online = r.peers.map { it.name }.toSet()
        fleet.hosts.filter { it.alwaysOn && it.name != host && it.tailnetName !in online }
            .forEach { out += Hint(HintKey.DOWN, it.name, " down", Tone.WARNING) }
    }
    if (s.fresh(s.syncBehind) == true) out += Hint(HintKey.SYNC, null, "sync behind", Tone.WARNING)
    if (r?.serverMode == true) out += Hint(HintKey.SERVER, null, "server mode", Tone.MUTED)
    return out
}

/** How long the oldest session has waited, in minutes; null when unknown or nothing waits. */
internal fun waitAge(since: Long?, nowMs: Long): Long? = since?.let { (nowMs / 1000 - it).takeIf { s -> s >= 0 }?.div(60) }

/** "40m", "2h", "1d": the wait's age, shown once it passes 10 minutes (idea O1). */
internal fun ageWord(minutes: Long): String? = when {
    minutes < 10 -> null
    minutes < 60 -> "${minutes}m"
    minutes < 24 * 60 -> "${minutes / 60}h"
    else -> "${minutes / (24 * 60)}d"
}

/**
 * The one-line T3 summary: "3 working · 1 waiting 40m"; warning while anything waits for you.
 * [waitMinutes]: age of the oldest wait (phone-status `waiting_since`), shown after 10 minutes.
 */
internal fun agentsLine(working: Int, waiting: Int, waitMinutes: Long? = null): Pair<String, Tone>? {
    val wait = waiting.takeIf { it > 0 }?.let { n -> listOfNotNull("$n waiting", waitMinutes?.let(::ageWord)).joinToString(" ") }
    val parts = listOfNotNull(working.takeIf { it > 0 }?.let { "$it working" }, wait)
    if (parts.isEmpty()) return null
    return parts.joinToString(" · ") to (if (waiting > 0) Tone.WARNING else Tone.MUTED)
}

/** At most this many hints on the edge (idea O12); errors always show, whatever their number. */
const val HINT_CAP = 3

/**
 * The edge's ceiling (amends spec §5.3): when more than [cap] hints apply, keep every error,
 * then warnings, then muted ones up to [cap], in their fixed display order, and end with
 * "+N more" (a tap opens the device sheet, where everything is).
 */
fun capHints(all: List<Hint>, cap: Int = HINT_CAP): List<Hint> {
    if (all.size <= cap) return all
    val rank = all.withIndex().sortedWith(compareBy({ -it.value.tone.ordinal }, { it.index }))
    val errors = all.count { it.tone == Tone.ERROR }
    val keep = rank.take(maxOf(cap, errors)).map { it.index }.toSet()
    val shown = all.filterIndexed { i, _ -> i in keep }
    if (shown.size == all.size) return all
    return shown + Hint(HintKey.MORE, null, "+${all.size - shown.size} more", Tone.MUTED)
}
