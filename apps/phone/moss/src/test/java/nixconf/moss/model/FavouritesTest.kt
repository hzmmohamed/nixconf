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
