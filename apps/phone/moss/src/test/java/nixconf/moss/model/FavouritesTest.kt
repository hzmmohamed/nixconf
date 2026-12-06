package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Test

class FavouritesTest {
    @Test
    fun dropsMissingAndCapsAtSix() {
        assertEquals(listOf("app:a"), favourites(listOf("app:a", "app:gone"), setOf("app:a")))
        val many = (1..8).map { "app:$it" }
        assertEquals(many.take(6), favourites(many, many.toSet()))
    }
}

class FavouriteToggleTest {
    @Test
    fun missingIdsDontCountButStayStored() {
        // A shortcut favourite missing for a while (Moss not home yet) must survive an add.
        val stored = listOf("app:1", "app:2", "app:3", "app:4", "app:5", "sc:gone")
        val installed = setOf("app:1", "app:2", "app:3", "app:4", "app:5", "app:new")
        assertEquals(stored + "app:new", toggleFavourite(stored, "app:new", installed))
    }

    @Test
    fun removing() {
        assertEquals(listOf("app:2"), toggleFavourite(listOf("app:1", "app:2"), "app:1", setOf("app:1", "app:2")))
    }

    @Test
    fun fullStaysFull() {
        val six = (1..6).map { "app:$it" }
        assertEquals(null, toggleFavourite(six, "app:7", six.toSet() + "app:7"))
    }

    @Test
    fun favouritesShowOnAnEmptyQueryToo() {
        assertEquals(true, showFavourites(searching = false, query = ""))
        assertEquals(true, showFavourites(searching = true, query = "  "))
        assertEquals(false, showFavourites(searching = true, query = "yt"))
    }
}
