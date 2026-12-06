package nixconf.moss.model

import nixconf.core.fleet.Fleet
import nixconf.core.fleet.FleetHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixes from docs/plans/2026-12-06-moss-ux-audit.md (finding numbers in the names). */
class AuditFixesTest {
    private val fleet = Fleet("tail1a9f7c.ts.net", 7654, listOf(FleetHost("butternut", "butternut"), FleetHost("fern", "fern")))
    private val cmds = commands(fleet)
    private fun app(label: String, alias: String? = null) = AppEntry("app:$label/.Main", label, label, alias)
    private val entries = listOf(app("Calculator"), app("Calendar"), app("Camera"), app("Settings")) + cmds

    @Test
    fun f1_remoteFragmentsNeverBeatAnApp() {
        assertEquals("Cafe Finder", rank("caf", listOf(app("Cafe Finder"), app("Clock")) + cmds, emptyMap()).first().entry.label)
        // Even a loose (letters-in-order) app match beats a remote action's fragment.
        assertEquals("Calendar Fun Facts", rank("caff", listOf(app("Calendar Fun Facts")) + cmds, emptyMap()).first().entry.label)
    }

    @Test
    fun f1_playNeedsItsHost() {
        val e = listOf(app("Play Store")) + cmds
        assertEquals("Play Store", rank("play", e, emptyMap()).first().entry.label)
        assertEquals("cmd:play b", rank("play b", e, emptyMap()).first().entry.id)
    }

    @Test
    fun f1_backgroundCommandsDontWinOnTheirLabel() {
        assertEquals("Calculator", rank("ca", entries, emptyMap()).first().entry.label)
        assertEquals("Settings", rank("se", entries, emptyMap()).first().entry.label)
        assertEquals("cmd:caffeine off", rank("caffeine off", entries, emptyMap()).first().entry.id)
        assertEquals("cmd:server b", rank("server b", entries, emptyMap()).first().entry.id)
    }

    @Test
    fun f1_disruptiveCommandsNeedASecondGo() {
        val byAlias = cmds.associateBy { it.alias }
        assertTrue(needsConfirm(byAlias["server b"]!!))
        assertTrue(needsConfirm(byAlias["fern up"]!!))
        assertTrue(needsConfirm(byAlias["fern down"]!!))
        assertFalse(needsConfirm(byAlias["caffeine b"]!!))
        assertFalse(needsConfirm(byAlias["ssh b"]!!))
        assertFalse(needsConfirm(app("Maps")))
    }

    @Test
    fun f1_backgroundCommandsSayWhereTheyRun() {
        assertEquals("runs on butternut", kindLabel(cmds.first { it.alias == "play b" }))
        assertEquals("command", kindLabel(cmds.first { it.alias == "ssh b" }))
        assertEquals("app", kindLabel(app("Maps")))
    }

    @Test
    fun f16_noHitsOffersAWebSearch() {
        val f = fallback("pyramid opening hours")
        assertEquals("Search the web for \"pyramid opening hours\"", f.label)
        assertEquals(CommandSpec.WebSearch("pyramid opening hours"), f.spec)
    }

    @Test
    fun f19_appAliasesRankFirst() {
        val e = listOf(app("YouTube", alias = "yt"), app("Yt Music"))
        assertEquals("YouTube", rank("yt", e, emptyMap()).first().entry.label)
    }

    @Test
    fun f33_arabicFolds() {
        val e = listOf(app("مكتبة"), app("على"))
        assertEquals("مكتبة", rank("مكتبه", e, emptyMap()).single().entry.label)
        assertEquals("على", rank("علي", e, emptyMap()).single().entry.label)
        assertEquals("مكتبة", rank("مكـتبة", e, emptyMap()).single().entry.label)
    }

    @Test
    fun f4_butternutUnreachableIsSaid() {
        val s = Fx.snap(routes = null).copy(routesFailedAt = Fx.NOW)
        assertEquals(Hint(HintKey.DOWN, "butternut", " unreachable", Tone.WARNING), hints(s, Fx.fleet).single())
        assertNull(hints(s.copy(vpnUp = false), Fx.fleet).firstOrNull { it.key == HintKey.DOWN })
        // a fresh answer wins over an older failure
        assertTrue(hints(Fx.snap().copy(routesFailedAt = Fx.NOW), Fx.fleet).none { it.text == " unreachable" })
    }
}
