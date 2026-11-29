package nixconf.grove

import nixconf.core.DiaryField
import org.junit.Assert.assertTrue
import org.junit.Test

// Pollen's keyboard refuses dictation in Grove's typed-entry field only when the field's
// package is one DiaryField lists: renaming Grove's application id without updating it would
// silently turn the protection off.
class DiaryFieldTest {
    @Test
    fun grove_application_ids_are_listed() {
        assertTrue(BuildConfig.APPLICATION_ID in DiaryField.PACKAGES)
        // The alpha build type's applicationIdSuffix (grove/build.gradle.kts).
        assertTrue("${BuildConfig.APPLICATION_ID}.alpha" in DiaryField.PACKAGES)
    }
}
