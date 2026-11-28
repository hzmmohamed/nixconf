package nixconf.phone.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MicTest {
    private val phone = MicInput(1, MicKind.PHONE, "Pixel 8")
    private val buds = MicInput(7, MicKind.BLUETOOTH, "Galaxy Buds")
    private val wired = MicInput(9, MicKind.WIRED, "")

    @Test
    fun auto_expects_a_headset_over_the_phone() {
        assertEquals(buds, autoPick(listOf(phone, wired, buds)))
        assertEquals(wired, autoPick(listOf(phone, wired)))
        assertEquals(phone, autoPick(listOf(phone)))
        assertNull(autoPick(emptyList()))
    }

    @Test
    fun mode_toggles_and_parses() {
        assertEquals(MicMode.PHONE, MicMode.AUTO.next())
        assertEquals(MicMode.AUTO, MicMode.PHONE.next())
        assertEquals(MicMode.PHONE, MicMode.of("PHONE"))
        assertEquals(MicMode.AUTO, MicMode.of(null))
        assertEquals(MicMode.AUTO, MicMode.of("garbage"))
    }
}
