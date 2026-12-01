package nixconf.grove

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

// Nothing from the diary ever reaches Google's backup, not even ciphertext (constraints.md).
// Both rule files live under res/xml and are read relative to the app module's working
// directory, same as Gradle resolves them at build time.
private fun parse(path: String): Document {
    val factory = DocumentBuilderFactory.newInstance()
    return factory.newDocumentBuilder().parse(File(path))
}

/** True if some descendant `<exclude>` under [tagName] matches [domain]/[path] exactly. */
private fun hasExclude(doc: Document, tagName: String, domain: String, path: String): Boolean {
    val sections = doc.getElementsByTagName(tagName)
    for (i in 0 until sections.length) {
        val section = sections.item(i) as Element
        val excludes = section.getElementsByTagName("exclude")
        for (j in 0 until excludes.length) {
            val exclude = excludes.item(j) as Element
            if (exclude.getAttribute("domain") == domain && exclude.getAttribute("path") == path) {
                return true
            }
        }
    }
    return false
}

class BackupRulesTest {
    @Test
    fun diary_excluded_everywhere() {
        val extraction = parse("src/main/res/xml/data_extraction_rules.xml")
        assertTrue(
            "cloud-backup must exclude files/diary/",
            hasExclude(extraction, "cloud-backup", "file", "diary/"),
        )
        assertTrue(
            "device-transfer must exclude files/diary/",
            hasExclude(extraction, "device-transfer", "file", "diary/"),
        )

        val fullBackup = parse("src/main/res/xml/backup_rules.xml")
        assertTrue(
            "full-backup-content must exclude files/diary/",
            hasExclude(fullBackup, "full-backup-content", "file", "diary/"),
        )
    }

    @Test
    fun diary_prefs_excluded_everywhere() {
        // The "diary" SharedPreferences file (diary.xml) holds device-key version numbers,
        // the recovery PEM and nudge state - restoring it onto a new phone with no matching
        // Keystore key would mislead the key-status logic (controller ruling).
        val extraction = parse("src/main/res/xml/data_extraction_rules.xml")
        assertTrue(
            "cloud-backup must exclude sharedpref diary.xml",
            hasExclude(extraction, "cloud-backup", "sharedpref", "diary.xml"),
        )
        assertTrue(
            "device-transfer must exclude sharedpref diary.xml",
            hasExclude(extraction, "device-transfer", "sharedpref", "diary.xml"),
        )

        val fullBackup = parse("src/main/res/xml/backup_rules.xml")
        assertTrue(
            "full-backup-content must exclude sharedpref diary.xml",
            hasExclude(fullBackup, "full-backup-content", "sharedpref", "diary.xml"),
        )
    }

    @Test
    fun sync_state_excluded_everywhere() {
        // files/diary-sync/: the pairing (which names this install's signing key) and the
        // upload queue. Restored onto another phone it would claim a key that isn't there.
        val extraction = parse("src/main/res/xml/data_extraction_rules.xml")
        for (section in listOf("cloud-backup", "device-transfer")) {
            assertTrue("$section must exclude files/diary-sync/", hasExclude(extraction, section, "file", "diary-sync/"))
        }
        val fullBackup = parse("src/main/res/xml/backup_rules.xml")
        assertTrue("full-backup-content must exclude files/diary-sync/", hasExclude(fullBackup, "full-backup-content", "file", "diary-sync/"))
    }

    @Test
    fun resume_key_excluded_everywhere() {
        // The wrapped resume key sits in the entry's own directory under files/diary/ (the
        // store's root), so the diary/ exclusions cover it; its Keystore key never leaves.
        val file = resumeKeyFile(File("diary"), "01M7Q5CQG00VKP61JMHXG1PGJ0")
        assertTrue("resume.key must live under diary/", file.path.startsWith("diary" + File.separator))
        val extraction = parse("src/main/res/xml/data_extraction_rules.xml")
        for (section in listOf("cloud-backup", "device-transfer")) {
            assertTrue("$section must exclude files/diary/", hasExclude(extraction, section, "file", "diary/"))
        }
        val fullBackup = parse("src/main/res/xml/backup_rules.xml")
        assertTrue("full-backup-content must exclude files/diary/", hasExclude(fullBackup, "full-backup-content", "file", "diary/"))
    }
}
