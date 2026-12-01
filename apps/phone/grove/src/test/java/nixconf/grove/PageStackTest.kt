package nixconf.grove

import nixconf.grove.ui.Page
import nixconf.grove.ui.PageStack
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenStackTest {
    @Test
    fun back_pops_one_level_and_home_stays() {
        val stack = PageStack.push(PageStack.push(PageStack.initial, Page.Settings), Page.Hidden)
        assertEquals(listOf(Page.Home, Page.Settings, Page.Hidden), stack)
        assertEquals(listOf(Page.Home, Page.Settings), PageStack.pop(stack))
        assertEquals(PageStack.initial, PageStack.pop(PageStack.pop(stack)))
        assertEquals(PageStack.initial, PageStack.pop(PageStack.initial))
    }

    @Test
    fun the_same_page_twice_is_one_level() {
        val stack = PageStack.push(PageStack.initial, Page.Entry("01A"))
        assertEquals(stack, PageStack.push(stack, Page.Entry("01A")))
        assertEquals(3, PageStack.push(stack, Page.Entry("01B")).size)
    }

    @Test
    fun round_trips_as_strings() {
        val stack = listOf(Page.Home, Page.Entry("01KX"), Page.Write, Page.Settings, Page.Hidden, Page.RecoveryKey, Page.MoodWords, Page.Sync, Page.Paper)
        assertEquals(
            listOf("home", "entry:01KX", "write", "settings", "hidden", "recovery-key", "mood-words", "sync", "paper"),
            PageStack.encode(stack),
        )
        assertEquals(stack, PageStack.decode(PageStack.encode(stack)))
    }

    @Test
    fun a_bad_save_still_lands_on_home() {
        assertEquals(PageStack.initial, PageStack.decode(emptyList()))
        assertEquals(listOf(Page.Home, Page.Settings), PageStack.decode(listOf("typed", "entry:", "settings")))
        assertEquals(listOf(Page.Home, Page.Write), PageStack.decode(listOf("write", "home")))
    }
}
