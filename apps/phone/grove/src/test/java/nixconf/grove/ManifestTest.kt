package nixconf.grove

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

// The manifest declares every permission a platform API the app calls insists on at run time:
// a missing one is not a lint nit but a SecurityException (BiometricPrompt.authenticate without
// USE_BIOMETRIC crashed every "Unlock" tap once the 300 s key window had passed).
class ManifestTest {
    private fun permissions(): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val nodes = doc.getElementsByTagName("uses-permission")
        return (0 until nodes.length).map {
            (nodes.item(it) as Element).getAttributeNS("http://schemas.android.com/apk/res/android", "name")
        }.toSet()
    }

    @Test
    fun declares_use_biometric_for_the_unlock_prompt() {
        assertTrue(permissions().contains("android.permission.USE_BIOMETRIC"))
    }

    @Test
    fun declares_notification_policy_for_quiet_mode() {
        // QuietMode: isNotificationPolicyAccessGranted is false (and the DND access screen
        // doesn't list Grove) without it.
        assertTrue(permissions().contains("android.permission.ACCESS_NOTIFICATION_POLICY"))
    }

    @Test
    fun network_only_for_sync() {
        // INTERNET is for diary-brain (sync/), ACCESS_NETWORK_STATE for SyncWorker's constraint.
        // Nothing else that reaches out (no location, contacts, accounts).
        val p = permissions()
        assertTrue(p.contains("android.permission.INTERNET"))
        assertTrue(p.contains("android.permission.ACCESS_NETWORK_STATE"))
        for (never in listOf("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "READ_CONTACTS", "GET_ACCOUNTS")) {
            assertTrue(never, !p.contains("android.permission.$never"))
        }
    }

    @Test
    fun camera_for_photos_but_no_media_read() {
        // CAMERA: CameraScreen's in-app capture (ImageCapture into memory, never a file). The
        // gallery goes through the system photo picker (PickVisualMedia), which needs no
        // permission: Grove never reads the media store itself.
        val p = permissions()
        assertTrue(p.contains("android.permission.CAMERA"))
        for (never in listOf("READ_MEDIA_IMAGES", "READ_MEDIA_VISUAL_USER_SELECTED", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE")) {
            assertTrue(never, !p.contains("android.permission.$never"))
        }
    }
}
