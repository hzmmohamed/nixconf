package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchKindsTest {
    private val signal = AppEntry("app:org.signal/.Main", "Signal", "org.signal")
    private val maps = AppEntry("app:com.maps/.Main", "Maps", "com.maps")
    private val chat = ShortcutEntry("org.signal", "new", "New chat", "Signal")
    private val ssh = commands(Fx.fleet).first { it.alias == "ssh b" }
    private val caffeine = commands(Fx.fleet).first { it.alias == "caffeine b" }
    private val dev = CommandEntry("dev", "Devices", CommandSpec.App("nixconf.moss"))
    private val host = HostEntry("maple", "server")
    private val all = listOf(signal, maps, chat, ssh, caffeine, dev, host)

    @Test fun `apps only by default, and Moss's own words always`() {
        assertEquals(listOf(signal, maps, dev), searchable(all, SearchKind.DEFAULT))
    }

    @Test fun `each switch adds its kind`() {
        assertEquals(listOf(signal, maps, ssh, dev), searchable(all, setOf(SearchKind.APPS, SearchKind.COMMANDS)))
        assertEquals(listOf(signal, maps, caffeine, dev), searchable(all, setOf(SearchKind.APPS, SearchKind.REMOTE)))
        assertEquals(all, searchable(all, SearchKind.entries.toSet()))
    }

    @Test fun `stored switches parse, apps can't be switched off, unknown names drop`() {
        assertEquals(SearchKind.DEFAULT, SearchKind.parse(null))
        assertEquals(setOf(SearchKind.APPS, SearchKind.DEVICES), SearchKind.parse(setOf("DEVICES", "GONE")))
    }

    @Test fun `remote actions and commands are told apart`() {
        assertEquals(SearchKind.REMOTE, kindOf(caffeine))
        assertEquals(SearchKind.COMMANDS, kindOf(ssh))
        assertNull(kindOf(dev))
    }

    @Test fun `the drawer lists apps A to Z without hidden ones`() {
        val zed = AppEntry("app:z/.M", "zoom", "z")
        val list = drawerList(listOf(zed, signal, chat, maps, ssh), hidden = setOf(maps.id))
        assertEquals(listOf("Signal", "zoom"), list.map { it.label })
    }

    @Test fun `kp with words hands them to KeePassDX`() {
        val e = keepassSearch("kp  gmail work ")!!
        assertEquals(CommandSpec.SendText(KEEPASSDX, "gmail work"), e.spec)
        assertEquals(SearchKind.KEEPASS, kindOf(e))
        assertNull(keepassSearch("kp"))
        assertNull(keepassSearch("kpx gmail"))
    }

    @Test fun `section letters`() {
        assertEquals("M", sectionOf("maps"))
        assertEquals("#", sectionOf("7zip"))
        assertEquals("#", sectionOf(""))
    }
}
