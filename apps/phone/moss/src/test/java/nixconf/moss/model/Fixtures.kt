package nixconf.moss.model

import nixconf.core.fleet.BatteryState
import nixconf.core.fleet.Fleet
import nixconf.core.fleet.FleetHost
import nixconf.core.fleet.Peer
import nixconf.core.fleet.Route
import nixconf.core.fleet.RoutesAnswer

// Made-up figures only (usage data never enters tests).
object Fx {
    const val NOW = 1_000_000_000L
    val fleet = Fleet(
        "tail1a9f7c.ts.net", 7654,
        listOf(
            FleetHost("butternut", "butternut", roles = listOf("desktop"), alwaysOn = true),
            FleetHost("fern", "fern", roles = listOf("cloud")),
            FleetHost("hazel", "hazel", roles = listOf("desktop")),
            FleetHost("maple", "maple", roles = listOf("server"), alwaysOn = true),
            FleetHost("peacelily", "peacelily", roles = listOf("server", "gpu")),
            FleetHost("phone", "wildflower", roles = listOf("phone")),
        ),
    )

    fun routes(
        route: String = "lan",
        gb: Double? = 2.4,
        verdict: String? = "on_track",
        waiting: Int? = 0,
        working: Int? = 0,
        server: Boolean? = false,
        peers: List<String> = listOf("maple", "peacelily", "wildflower"),
    ) = RoutesAnswer("butternut", peers.map { Peer(it, "lan") }, Route(route, gb), verdict, waiting, working, server)

    fun snap(
        routes: RoutesAnswer? = routes(),
        routesAge: Long = 0,
        battery: BatteryState? = BatteryState(onAc = true, percent = 100),
        vpnUp: Boolean? = true,
        sync: Boolean? = false,
        models: Boolean? = true,
    ) = Snapshot(
        now = NOW,
        vpnUp = vpnUp,
        routes = routes?.let { Timed(it, NOW - routesAge) },
        battery = battery?.let { Timed(it, NOW) },
        syncBehind = sync?.let { Timed(it, NOW) },
        modelsLoaded = models?.let { Timed(it, NOW) },
    )
}
