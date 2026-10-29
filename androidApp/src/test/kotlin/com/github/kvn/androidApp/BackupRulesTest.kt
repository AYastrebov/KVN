package com.github.kvn.androidApp

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pin tests that keep KVN's data out of Android backups, for the reason in `docs/architecture/android.md`,
 * "Backups". They read the files as source, since nothing at runtime chooses backup behaviour; the merged
 * manifest and the real backup paths are checked on an emulator.
 */
class BackupRulesTest {
    @Test
    fun `the manifest opts out of backup and names both rule files`() {
        val application = parse("src/main/AndroidManifest.xml").getElementsByTagName("application").item(0) as Element
        assertEquals("false", application.androidAttribute("allowBackup"))
        assertEquals("@xml/data_extraction_rules", application.androidAttribute("dataExtractionRules"))
        assertEquals("@xml/full_backup_content", application.androidAttribute("fullBackupContent"))
    }

    @Test
    fun `data extraction rules exclude every domain from cloud backup and device transfer`() {
        val root = parse("src/main/res/xml/data_extraction_rules.xml")
        assertEquals("data-extraction-rules", root.tagName)
        val sections = root.childElements()
        assertEquals(listOf("cloud-backup", "device-transfer"), sections.map { it.tagName })
        sections.forEach { assertExcludesEverything(it) }
    }

    @Test
    fun `full backup content excludes every domain`() {
        val root = parse("src/main/res/xml/full_backup_content.xml")
        assertEquals("full-backup-content", root.tagName)
        assertExcludesEverything(root)
    }

    // An include would switch the default to "only what is included" and let that path out.
    private fun assertExcludesEverything(section: Element) {
        val rules =
            section.childElements().map { Triple(it.tagName, it.getAttribute("domain"), it.getAttribute("path")) }
        assertEquals(ALL_DOMAINS.map { Triple("exclude", it, ".") }.toSet(), rules.toSet(), "<${section.tagName}>")
    }

    private fun parse(path: String): Element =
        DocumentBuilderFactory
            .newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(File(path))
            .documentElement

    private fun Element.androidAttribute(name: String): String = getAttributeNS(ANDROID_NS, name)

    private fun Element.childElements(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

        // Every domain both formats accept, the device-protected ones included.
        val ALL_DOMAINS =
            setOf(
                "root",
                "file",
                "database",
                "sharedpref",
                "external",
                "device_root",
                "device_file",
                "device_database",
                "device_sharedpref",
            )
    }
}
