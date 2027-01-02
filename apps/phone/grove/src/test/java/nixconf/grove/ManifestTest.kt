package nixconf.grove

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

// The manifest declares every permission a platform API the app calls insists on at run time:
// a missing one is not a lint nit but a SecurityException (BiometricPrompt.authenticate without
// USE_BIOMETRIC crashed every "Unlock" tap once the 300 s key window had passed).
class ManifestTest {
    private val ns = "http://schemas.android.com/apk/res/android"

    private fun manifest() = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))

    private fun elements(tag: String): List<Element> {
        val nodes = manifest().getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun permissions(): Set<String> = elements("uses-permission").map { it.getAttributeNS(ns, "name") }.toSet()

    private fun receiver(name: String): Element = elements("receiver").single { it.getAttributeNS(ns, "name") == name }

    private fun actions(e: Element): Set<String> {
        val nodes = e.getElementsByTagName("action")
        return (0 until nodes.length).map { (nodes.item(it) as Element).getAttributeNS(ns, "name") }.toSet()
    }

    @Test
    fun the_diary_is_single_top() {
        // The weekly nudge opens the Review in the diary already on screen (onNewIntent), not in a second one.
        val diary = elements("activity").single { it.getAttributeNS(ns, "name") == ".ui.DiaryActivity" }
        assertEquals("singleTop", diary.getAttributeNS(ns, "launchMode"))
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

    @Test
    fun quiet_failsafe_runs_before_the_first_unlock() {
        // An unattended reboot mid-session must not mute the morning alarm: the failsafe runs at
        // LOCKED_BOOT_COMPLETED (direct boot), and at BOOT_COMPLETED too.
        val r = receiver(".QuietBootReceiver")
        assertEquals("true", r.getAttributeNS(ns, "directBootAware"))
        assertEquals("true", r.getAttributeNS(ns, "exported"))
        assertEquals(setOf("android.intent.action.LOCKED_BOOT_COMPLETED", "android.intent.action.BOOT_COMPLETED"), actions(r))
    }

    @Test
    fun only_the_quiet_boot_receiver_is_direct_boot_aware() {
        // Everything else reads credential-encrypted storage (the diary, its prefs).
        val aware = listOf("activity", "service", "receiver", "provider").flatMap(::elements)
            .filter { it.getAttributeNS(ns, "directBootAware") == "true" }
            .map { it.getAttributeNS(ns, "name") }
        assertEquals(listOf(".QuietBootReceiver"), aware)
    }

    @Test
    fun quiet_watchdog_is_private_and_inexact() {
        // Only Grove's own alarm reaches it (explicit component), and it needs no exact alarms.
        val r = receiver(".QuietWatchdogReceiver")
        assertEquals("false", r.getAttributeNS(ns, "exported"))
        assertTrue(actions(r).isEmpty())
        val p = permissions()
        for (never in listOf("SCHEDULE_EXACT_ALARM", "USE_EXACT_ALARM")) assertTrue(never, !p.contains("android.permission.$never"))
    }
}
