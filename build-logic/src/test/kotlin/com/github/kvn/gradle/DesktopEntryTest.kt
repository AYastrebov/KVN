package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The menu entry's window class, without building a package: the class the
 * JDK gives the windows, where jpackage puts the entry, and the edit that
 * ties the two together.
 */
class DesktopEntryTest {
    /** What jpackage wrote for KVN 1.0.0, verbatim. */
    private val jpackageEntry =
        listOf(
            "[Desktop Entry]",
            "Name=KVN",
            "Comment=KVN",
            "Exec=/opt/kvn/bin/KVN",
            "Icon=/opt/kvn/lib/KVN.png",
            "Terminal=false",
            "Type=Application",
            "Categories=Unknown",
            "MimeType=",
        ).joinToString("\n")

    @Test
    fun theWindowClassIsTheMainClassWithDashes() {
        assertEquals("com-github-kvn-desktopApp-MainKt", awtWindowClass("com.github.kvn.desktopApp.MainKt"))
    }

    @Test
    fun theEntryLivesUnderLibNamedAfterThePackage() {
        assertEquals("/opt/kvn/lib/kvn-KVN.desktop", installedDesktopEntryPath("/opt/kvn/", "KVN"))
    }

    @Test
    fun theWindowClassBecomesTheGroupsFirstKey() {
        val fixed = withStartupWmClass(jpackageEntry, "com-github-kvn-desktopApp-MainKt")

        val lines = fixed.lines()
        assertEquals("[Desktop Entry]", lines[0])
        assertEquals("StartupWMClass=com-github-kvn-desktopApp-MainKt", lines[1])
        assertEquals(jpackageEntry.lines().drop(1), lines.drop(2), "the rest is untouched")
    }

    @Test
    fun anExistingWindowClassIsReplacedNotDuplicated() {
        val once = withStartupWmClass(jpackageEntry, "old")
        val twice = withStartupWmClass(once, "new")

        assertEquals(1, twice.lines().count { it.startsWith("StartupWMClass=") })
        assertEquals("StartupWMClass=new", twice.lines()[1])
    }

    /** The spec filter, run through a shell as rpmrebuild runs it, on the scriptlet jpackage writes. */
    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    fun theUninstallScriptletOnlyRemovesTheEntryOnARealRemoval() {
        val preun =
            listOf(
                "%preun",
                "package_type=rpm",
                "",
                "xdg-desktop-menu uninstall /opt/kvn/lib/kvn-KVN.desktop",
                "%post",
                "xdg-desktop-menu install /opt/kvn/lib/kvn-KVN.desktop",
            ).joinToString("\n")
        val process = ProcessBuilder("sh", "-c", GUARD_PREUN_MENU_UNINSTALL).start()
        process.outputStream.use { it.write(preun.toByteArray()) }
        val filtered =
            process.inputStream
                .bufferedReader()
                .readText()
                .trimEnd()
        assertEquals(0, process.waitFor())

        val lines = filtered.lines()
        val guarded = "if [ \"${'$'}1\" = 0 ]; then xdg-desktop-menu uninstall /opt/kvn/lib/kvn-KVN.desktop; fi"
        assertEquals(guarded, lines[3])
        assertEquals("xdg-desktop-menu install /opt/kvn/lib/kvn-KVN.desktop", lines[5], "the install line is untouched")
    }

    @Test
    fun aFileWithoutTheGroupIsRefused() {
        assertFailsWith<IllegalStateException> { withStartupWmClass("Name=KVN", "x") }
    }
}
