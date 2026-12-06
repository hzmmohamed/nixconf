package nixconf.moss.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BindingsTest {
    private val yt = AppEntry("app:com.google.android.youtube/.Main", "YouTube", "com.google.android.youtube")
    private val b = Binding("Y", listOf(listOf(Pt(0f, 0f), Pt(1f, 2f)), listOf(Pt(3f, 4f))), yt.id)

    @Test
    fun resolvesInstalledTarget() {
        assertEquals(yt, resolve(b, mapOf(yt.id to yt)))
    }

    @Test
    fun uninstalledTargetIsMissing() {
        assertNull(resolve(b, emptyMap()))
    }

    @Test
    fun jsonRoundTrip() {
        assertEquals(listOf(b), bindingsFromJson(bindingsToJson(listOf(b))))
        assertEquals(emptyList<Binding>(), bindingsFromJson("not json"))
    }
}
