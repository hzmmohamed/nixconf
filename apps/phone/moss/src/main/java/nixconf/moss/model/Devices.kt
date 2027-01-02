package nixconf.moss.model

import nixconf.core.fleet.Fleet

/**
 * A row of the device sheet: name, role, then its states (null tone = faint: off or unknown);
 * [asleep]: off by design (its menu may offer `wake`).
 */
data class DeviceRow(val name: String, val role: String, val states: List<Pair<String, Tone?>>, val asleep: Boolean = false)

/** How long a woken host may take to show up in /routes (`wake` itself waits 3 min). */
const val WAKE_WINDOW_MS = 3 * 60_000L

/** How long "didn't wake" stays on the row after the window; then plain "asleep" again. */
const val WAKE_FAILED_SHOWN_MS = 10 * 60_000L

/** Wakes still worth showing: not yet online in fresh routes, not long past the window. */
fun stillWaking(s: Snapshot, fleet: Fleet, waking: Map<String, Long>): Map<String, Long> {
    val online = s.freshRoutes?.peers?.map { it.name }?.toSet().orEmpty()
    return waking.filter { (name, since) ->
        s.now - since < WAKE_WINDOW_MS + WAKE_FAILED_SHOWN_MS && fleet.hosts.none { it.name == name && it.tailnetName in online }
    }
}

private val ROLE = mapOf("phone" to "this phone", "desktop" to "desk", "server" to "server", "cloud" to "cloud")

/**
 * Every host of the registry, fine ones too (spec §5.6), in garden words (idea F4): an always-on
 * host that's up is "evergreen", another "awake"; one off by design "asleep" (a cloud box
 * "dormant"). Faults stay literal: "down", "tailnet off", "on battery", "unreachable".
 * [waking] (host → when the wake was sent): "waking…" until it shows up, "didn't wake" once
 * [WAKE_WINDOW_MS] passes without it.
 */
fun devices(s: Snapshot, fleet: Fleet, waking: Map<String, Long> = emptyMap()): List<DeviceRow> {
    val r = s.freshRoutes
    val host = routesHost(s, fleet)
    val online = r?.peers?.map { it.name }?.toSet()
    return fleet.hosts.map { h ->
        val states = ArrayList<Pair<String, Tone?>>()
        var asleep = false
        when {
            "phone" in h.roles -> {
                when (s.vpnUp) {
                    true -> states += "tailnet on" to Tone.MUTED
                    false -> states += "tailnet off" to Tone.ERROR
                    null -> {}
                }
                r?.you?.gbToday?.let { states += dataText(it) to dataTone(r.verdict) }
            }
            h.name == host -> {
                when (r?.you?.route) {
                    "lan" -> states += "LAN" to Tone.MUTED
                    "relay" -> states += "relay" to Tone.WARNING
                    "internet" -> states += "net" to Tone.WARNING
                    "idle" -> states += "idle" to Tone.MUTED
                }
                s.fresh(s.battery)?.let {
                    states += if (it.onAc) "on AC" to Tone.MUTED else (it.percent?.let { p -> "on battery $p%" } ?: "on battery") to Tone.ERROR
                }
                r?.working?.takeIf { it > 0 }?.let { states += "$it working" to Tone.MUTED }
                r?.waiting?.takeIf { it > 0 }?.let { n ->
                    states += listOfNotNull("$n waiting", waitAge(r.waitingSince, s.now)?.let(::ageWord)).joinToString(" ") to Tone.WARNING
                }
                if (r?.serverMode == true) states += "server mode" to Tone.MUTED
            }
            online == null -> {}
            h.tailnetName in online -> {
                states += (if (h.alwaysOn) "evergreen" else "awake") to Tone.MUTED
                if (h.services.any { it.name == "llama" } || "gpu" in h.roles) {
                    if (s.fresh(s.modelsLoaded) == false) states += "models cold" to null
                }
            }
            h.alwaysOn -> states += "down" to Tone.WARNING
            else -> {
                asleep = true
                val since = waking[h.name]
                states += when {
                    since == null -> (if ("cloud" in h.roles) "dormant" else "asleep") to null
                    s.now - since < WAKE_WINDOW_MS -> "waking…" to Tone.MUTED
                    else -> "didn't wake" to Tone.WARNING
                }
            }
        }
        if (states.isEmpty()) states += "unknown" to null
        DeviceRow(h.name, h.roles.firstNotNullOfOrNull { ROLE[it] } ?: h.roles.firstOrNull().orEmpty(), states, asleep)
    }
}
