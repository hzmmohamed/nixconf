package nixconf.moss.model

import nixconf.core.fleet.Fleet

/** A row of the device sheet: name, role, then its states (null tone = faint: off or unknown). */
data class DeviceRow(val name: String, val role: String, val states: List<Pair<String, Tone?>>)

private val ROLE = mapOf("phone" to "this phone", "desktop" to "desk", "server" to "server", "cloud" to "cloud")

/**
 * Every host of the registry, fine ones too (spec §5.6), in garden words (idea F4): an always-on
 * host that's up is "evergreen", another "awake"; one off by design "asleep" (a cloud box
 * "dormant"). Faults stay literal: "down", "tailnet off", "on battery", "unreachable".
 */
fun devices(s: Snapshot, fleet: Fleet): List<DeviceRow> {
    val r = s.freshRoutes
    val host = routesHost(s, fleet)
    val online = r?.peers?.map { it.name }?.toSet()
    return fleet.hosts.map { h ->
        val states = ArrayList<Pair<String, Tone?>>()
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
            else -> states += (if ("cloud" in h.roles) "dormant" else "asleep") to null
        }
        if (states.isEmpty()) states += "unknown" to null
        DeviceRow(h.name, h.roles.firstNotNullOfOrNull { ROLE[it] } ?: h.roles.firstOrNull().orEmpty(), states)
    }
}
