package nixconf.moss.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** A recorded gesture (two samples) and the entry id it opens. */
@Serializable
data class Binding(val gestureName: String, val samples: List<List<Pt>>, val targetId: String)

/** The entry a binding opens; null when it's gone (uninstalled app): settings shows it as missing. */
fun resolve(b: Binding, entries: Map<String, Entry>): Entry? = entries[b.targetId]

fun templatesOf(bindings: List<Binding>): List<Template> =
    bindings.flatMap { b -> b.samples.map { Template(b.gestureName, it) } }

private val json = Json { ignoreUnknownKeys = true }

fun bindingsToJson(list: List<Binding>): String = json.encodeToString(ListSerializer(Binding.serializer()), list)

fun bindingsFromJson(text: String): List<Binding> = try {
    json.decodeFromString(ListSerializer(Binding.serializer()), text)
} catch (e: Exception) {
    emptyList()
}
