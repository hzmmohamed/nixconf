package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RankTest {
    private fun app(label: String, pkg: String = label.lowercase().filter { it.isLetter() }) =
        AppEntry(id = "app:$pkg/.Main", label = label, pkg = pkg)

    private fun ssh(host: String, alias: String) =
        CommandEntry(alias = alias, label = "ssh $host", spec = CommandSpec.Termux(listOf("ssh", "-p", "7654", host), "ssh $host"))

    private val entries = listOf(
        app("Signal"), app("YouTube"), app("Météo"), app("واتساب", "whatsapp"), app("", "blank"),
        app("Maps", "maps.a"), app("Maps", "maps.b"),
        ssh("butternut", "ssh b"), ssh("maple", "ssh m"), ssh("peacelily", "ssh p"),
    )

    private fun labels(q: String, f: Map<String, Double> = emptyMap()) = rank(q, entries, f).map { it.entry.label }

    @Test
    fun exactAliasFirst() {
        assertEquals("ssh butternut", labels("ssh b").first())
        assertEquals("ssh butternut", labels("SSH B").first())
    }

    @Test
    fun aliasPrefixCounts() {
        assertEquals("ssh peacelily", labels("ssh p").first())
    }

    @Test
    fun ssOrderAndFrecency() {
        assertEquals(listOf("ssh butternut", "ssh maple", "ssh peacelily"), labels("ss"))
        assertEquals("ssh peacelily", labels("ss", mapOf("cmd:ssh p" to 3.0)).first())
    }

    @Test
    fun prefixBeatsWordPrefixBeatsSubsequence() {
        val hits = labels("ma")
        assertEquals(listOf("Maps", "Maps", "ssh maple"), hits)
    }

    @Test
    fun subsequenceMarksMatchedLetters() {
        val hit = rank("yt", entries, emptyMap()).single()
        assertEquals("YouTube", hit.entry.label)
        assertEquals(listOf(0..0, 3..3), hit.matched)
    }

    @Test
    fun diacriticsIgnored() {
        assertEquals(listOf("Météo"), labels("mete"))
    }

    @Test
    fun arabicLabelFound() {
        assertEquals(listOf("واتساب"), labels("وات"))
    }

    @Test
    fun emptyLabelNeverAHit() {
        assertTrue(rank("b", entries, emptyMap()).none { it.entry.label.isEmpty() })
    }

    @Test
    fun duplicateLabelsKeptWithDistinctIds() {
        val ids = rank("maps", entries, emptyMap()).map { it.entry.id }
        assertEquals(listOf("app:maps.a/.Main", "app:maps.b/.Main"), ids)
    }

    @Test
    fun emptyQueryNoHits() {
        assertEquals(emptyList<Hit>(), rank("  ", entries, emptyMap()))
    }
}
