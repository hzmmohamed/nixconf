package nixconf.moss.model

import java.text.Normalizer
import java.util.Locale

/** A label folded for matching: lower case, accents stripped; [map] gives each char's index in the original. */
internal class Folded(val text: String, val map: IntArray)

/** Arabic letters typed interchangeably: alef maqsura/yeh, teh marbuta/heh (audit F33). */
private val ARABIC_FOLD = mapOf('ى' to 'ي', 'ة' to 'ه')

internal fun fold(s: String): Folded {
    val out = StringBuilder()
    val map = ArrayList<Int>()
    s.forEachIndexed { i, c ->
        if (c == 'ـ') return@forEachIndexed // tatweel: stretching, not a letter
        Normalizer.normalize(c.toString(), Normalizer.Form.NFD).forEach { d ->
            if (Character.getType(d) != Character.NON_SPACING_MARK.toInt()) {
                out.append(ARABIC_FOLD[d] ?: d.lowercaseChar())
                map.add(i)
            }
        }
    }
    return Folded(out.toString().lowercase(Locale.ROOT), map.toIntArray())
}

private const val ALIAS = 0
private const val PREFIX = 1
private const val WORD = 2
private const val SUBSEQ = 3
/** Remote actions' fragments and label matches: below every app match (review I6). */
private const val REMOTE = 4

private fun isWordStart(t: String, i: Int) = i == 0 || t[i - 1] in " -._"

/** Ranges (in folded indices) where [q] matches [t] at [tier], or null. */
private fun matchLabel(q: String, t: String): Pair<Int, List<IntRange>>? {
    if (t.startsWith(q)) return PREFIX to listOf(0 until q.length)
    var from = t.indexOf(q, 1)
    while (from > 0) {
        if (isWordStart(t, from)) return WORD to listOf(from until from + q.length)
        from = t.indexOf(q, from + 1)
    }
    val idx = ArrayList<Int>()
    var j = 0
    for (i in t.indices) {
        if (j < q.length && t[i] == q[j]) {
            idx.add(i)
            j++
        }
    }
    return if (j == q.length) SUBSEQ to idx.map { it..it } else null
}

/** Folded ranges back onto the original label, adjacent ones merged. */
private fun unfold(f: Folded, ranges: List<IntRange>): List<IntRange> {
    val idx = ranges.flatMap { r -> r.map { f.map[it] } }.distinct().sorted()
    val out = ArrayList<IntRange>()
    for (i in idx) {
        val last = out.lastOrNull()
        if (last != null && last.last + 1 == i) out[out.size - 1] = last.first..i else out.add(i..i)
    }
    return out
}

/**
 * Search: exact alias, then label or alias prefix, then a word's prefix, then letters in order
 * (vicinae-like). Ties by frecency, then label, then id. Best first; the UI puts the best
 * nearest the thumb. Entries without a label never match.
 */
fun rank(query: String, entries: List<Entry>, frecency: Map<String, Double>): List<Hit> {
    val q = fold(query.trim()).text
    if (q.isEmpty()) return emptyList()
    data class Scored(val tier: Int, val hit: Hit)
    val scored = entries.mapNotNull { e ->
        if (e.label.isBlank()) return@mapNotNull null
        val alias = e.alias?.let { fold(it).text }
        val label = fold(e.label)
        when {
            alias != null && alias == q -> Scored(ALIAS, Hit(e, emptyList()))
            e.isRemote -> when {
                // A remote action never wins on its label or a fragment: its alias reaches the top
                // only once the query has its whole first word ("caffeine", "server").
                alias != null && alias.startsWith(q) && q.length >= alias.substringBefore(' ').length -> Scored(PREFIX, Hit(e, emptyList()))
                alias != null && alias.startsWith(q) -> Scored(REMOTE, Hit(e, emptyList()))
                else -> matchLabel(q, label.text)?.let { (_, r) -> Scored(REMOTE, Hit(e, unfold(label, r))) }
            }
            else -> {
                val m = matchLabel(q, label.text)
                when {
                    m != null && (m.first == PREFIX || alias == null || !alias.startsWith(q)) ->
                        Scored(m.first, Hit(e, unfold(label, m.second)))
                    alias != null && alias.startsWith(q) -> Scored(PREFIX, Hit(e, emptyList()))
                    m != null -> Scored(m.first, Hit(e, unfold(label, m.second)))
                    else -> null
                }
            }
        }
    }
    return scored.sortedWith(
        compareBy<Scored> { it.tier }
            .thenByDescending { frecency[it.hit.entry.id] ?: 0.0 }
            .thenBy { it.hit.entry.label.lowercase(Locale.ROOT) }
            .thenBy { it.hit.entry.id },
    ).map { it.hit }
}
