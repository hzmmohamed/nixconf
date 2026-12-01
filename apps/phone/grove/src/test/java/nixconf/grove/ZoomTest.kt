package nixconf.grove

import nixconf.grove.ui.Zoom
import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomTest {
    private fun assertPair(expected: Pair<Float, Float>, actual: Pair<Float, Float>) {
        assertEquals(expected.first, actual.first, 0.001f)
        assertEquals(expected.second, actual.second, 0.001f)
    }

    @Test
    fun fit_keeps_the_aspect() {
        assertPair(360f to 480f, Zoom.fit(360f, 620f, 3000f, 4000f)) // portrait page, width-limited
        assertPair(360f to 270f, Zoom.fit(360f, 620f, 4000f, 3000f))
        assertPair(310f to 620f, Zoom.fit(360f, 620f, 1000f, 2000f)) // height-limited
        assertPair(0f to 0f, Zoom.fit(360f, 620f, 0f, 0f))
    }

    @Test
    fun pan_stops_at_the_photo_edges() {
        assertEquals(0f, Zoom.maxPan(620f, 480f, 1f), 0.001f) // smaller than the screen: centred
        assertEquals(170f, Zoom.maxPan(620f, 480f, 2f), 0.001f)
        assertEquals(180f, Zoom.maxPan(360f, 360f, 2f), 0.001f)
        assertEquals(180f, Zoom.clampPan(500f, 360f, 360f, 2f), 0.001f)
        assertEquals(-180f, Zoom.clampPan(-500f, 360f, 360f, 2f), 0.001f)
        assertEquals(40f, Zoom.clampPan(40f, 360f, 360f, 2f), 0.001f)
        assertEquals(0f, Zoom.clampPan(40f, 360f, 360f, 1f), 0.001f)
    }

    @Test
    fun visible_part_for_the_mini_map() {
        assertPair(0f to 1f, Zoom.visible(360f, 360f, 1f, 0f))
        assertPair(0.25f to 0.75f, Zoom.visible(360f, 360f, 2f, 0f))
        assertPair(0f to 0.5f, Zoom.visible(360f, 360f, 2f, 180f)) // panned right: the start shows
        assertPair(0.5f to 1f, Zoom.visible(360f, 360f, 2f, -180f))
        assertPair(0f to 1f, Zoom.visible(620f, 480f, 1f, 0f)) // whole photo, with margins
    }

    @Test
    fun capture_rotation_follows_how_the_phone_is_held() {
        // OrientationEventListener degrees -> ImageCapture target rotation (Surface.ROTATION_*).
        assertEquals(android.view.Surface.ROTATION_0, captureRotation(0))
        assertEquals(android.view.Surface.ROTATION_0, captureRotation(30))
        assertEquals(android.view.Surface.ROTATION_0, captureRotation(330))
        assertEquals(android.view.Surface.ROTATION_270, captureRotation(90))
        assertEquals(android.view.Surface.ROTATION_180, captureRotation(180))
        assertEquals(android.view.Surface.ROTATION_90, captureRotation(270))
        assertEquals(android.view.Surface.ROTATION_270, captureRotation(45))
        assertEquals(android.view.Surface.ROTATION_90, captureRotation(314))
    }
}
