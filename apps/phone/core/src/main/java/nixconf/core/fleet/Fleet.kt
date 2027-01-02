package nixconf.core.fleet

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * The fleet as the phone sees it: assets/fleet.json, rendered from the hosts registry
 * (modules/hosts-registry.nix) by `nix run .#phone-fleet`; never edit by hand.
 */
@Serializable
data class Fleet(val domain: String, val sshPort: Int, val hosts: List<FleetHost>) {
    companion object
}

@Serializable
data class FleetHost(
    val name: String,
    val tailnetName: String,
    val roles: List<String> = emptyList(),
    val alwaysOn: Boolean = false,
    /** Has a MAC in the registry: butternut's POST /wake/<host> can send it a magic packet. */
    val wakeable: Boolean = false,
    val services: List<FleetService> = emptyList(),
)

@Serializable
data class FleetService(val name: String, val url: String)

private val json = Json { ignoreUnknownKeys = true }

/** Parses fleet.json; throws [IllegalArgumentException] when it isn't the generated shape. */
fun parseFleet(text: String): Fleet = try {
    json.decodeFromString(Fleet.serializer(), text)
} catch (e: SerializationException) {
    throw IllegalArgumentException("not a fleet file: ${e.message}", e)
}

fun Fleet.host(name: String): FleetHost? = hosts.firstOrNull { it.name == name }

fun FleetHost.service(name: String): FleetService? = services.firstOrNull { it.name == name }

/** The generated asset merged into every app that depends on :core. */
fun Fleet.Companion.load(context: Context): Fleet =
    context.assets.open("fleet.json").bufferedReader().use { parseFleet(it.readText()) }
