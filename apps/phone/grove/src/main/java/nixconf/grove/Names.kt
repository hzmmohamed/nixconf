package nixconf.grove

import java.io.File
import java.io.IOException
import java.security.PrivateKey
import java.util.Locale
import javax.crypto.spec.OAEPParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nixconf.grove.sync.SealedJsonFile

/**
 * The form two spellings of a name share: diary-brain's `textfold.fold` (no article rule), plus
 * trimmed and single-spaced. It must stay in step with the brain's.
 */
object NameFold {
    private val spaces = Regex("[\\s\\p{Z}]+")

    fun fold(name: String): String {
        val mapped = buildString {
            for (c in name) {
                when (c) {
                    'أ', 'إ', 'آ', 'ٱ' -> append('ا')
                    'ى' -> append('ي')
                    'ة' -> append('ه')
                    in '\u064B'..'\u0652', '\u0670', '\u0640' -> Unit
                    else -> append(c)
                }
            }
        }
        // Python's casefold, which lowercase alone is not: ß is "ss", a final ς is σ, and the
        // dotless ı stays itself.
        val folded = mapped.split('ı').joinToString("ı") {
            it.uppercase(Locale.ROOT).lowercase(Locale.ROOT).replace("ß", "ss").replace('ς', 'σ')
        }
        return folded.replace(spaces, " ").trim()
    }
}

/** What the user said about a suggested name; the words are the file format. */
@Suppress("EnumEntryName")
enum class NameChoice { keep, drop }

/**
 * What the user said about one name: [folded] is its key within [kind], [shown] the spelling it
 * was decided on. [choice] is null while only [wantToReturn] is set.
 */
@Serializable
data class NameDecision(
    val kind: String,
    val folded: String,
    val shown: String,
    val choice: NameChoice? = null,
    val wantToReturn: Boolean? = null,
    val decidedAt: Long,
)

/** The keep/drop decisions on suggested names, for every week: one per kind and folded name. */
@Serializable
data class NameBook(val decisions: List<NameDecision> = emptyList(), val format: Int = 1) {
    fun get(kind: String, name: String): NameDecision? {
        val folded = NameFold.fold(name)
        return decisions.firstOrNull { it.kind == kind && it.folded == folded }
    }

    /** Replaces the decision on [name]; null removes it, so Undo is `set` of what [get] gave before. */
    fun set(kind: String, name: String, decision: NameDecision?): NameBook {
        val folded = NameFold.fold(name)
        val others = decisions.filterNot { it.kind == kind && it.folded == folded }
        return copy(decisions = if (decision == null) others else others + decision.copy(kind = kind, folded = folded))
    }

    fun keep(kind: String, name: String, at: Long): NameBook = change(kind, name, at) { it.copy(shown = name, choice = NameChoice.keep) }

    fun drop(kind: String, name: String, at: Long): NameBook = change(kind, name, at) { it.copy(shown = name, choice = NameChoice.drop) }

    fun wantToReturn(kind: String, name: String, on: Boolean, at: Long): NameBook = change(kind, name, at) { it.copy(wantToReturn = on) }

    private fun change(kind: String, name: String, at: Long, edit: (NameDecision) -> NameDecision): NameBook {
        val old = get(kind, name) ?: NameDecision(kind, NameFold.fold(name), name, decidedAt = at)
        return set(kind, name, edit(old).copy(decidedAt = at))
    }
}

private val NameJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/**
 * The [NameBook] sealed at rest as [file], one [ROLE_NAMES] frame ([SealedJsonFile]) to this
 * phone's own [recipients]. It never leaves the phone.
 */
class NameStore(private val file: File, recipients: () -> List<Recipient>, openOaep: OAEPParameterSpec) {
    private val sealed = SealedJsonFile(file.name, ROLE_NAMES, recipients, openOaep)
    private val dir: File = file.absoluteFile.parentFile!!

    /**
     * An empty book when there is no file. Throws [IOException] when there is one that won't
     * open, so nobody takes it for empty and saves over it.
     */
    fun load(privateKey: PrivateKey): NameBook {
        if (!file.exists()) return NameBook()
        val json = try {
            sealed.read(dir, privateKey)
        } catch (e: Exception) {
            throw IOException("cannot open ${file.name}", e)
        } ?: throw IOException("cannot open ${file.name}")
        return try {
            NameJson.decodeFromString(NameBook.serializer(), String(json, Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            // Not chained: the parser's message quotes the decrypted JSON.
            throw IOException("cannot read ${file.name}")
        }
    }

    /** Replaces the file whole, under a fresh key, or not at all. */
    fun save(book: NameBook) {
        dir.mkdirs()
        sealed.write(dir, NameJson.encodeToString(NameBook.serializer(), book).toByteArray(Charsets.UTF_8))
    }
}
