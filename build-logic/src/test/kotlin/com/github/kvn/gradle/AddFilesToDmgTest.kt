package com.github.kvn.gradle

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AddFilesToDmgTest {
    @TempDir
    lateinit var tmp: File

    private fun run(command: List<String>) {
        val p = ProcessBuilder(command).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), "${command.joinToString(" ")}\n$out")
    }

    @Test
    fun `addFilesToDmgPutsEachFileAtTheVolumeRootAndKeepsTheRest`() {
        assumeTrue(System.getProperty("os.name").orEmpty().startsWith("Mac"))
        val src = File(tmp, "src").apply { mkdirs() }
        File(src, "a.txt").writeText("alpha")
        val dmg = File(tmp, "test.dmg")
        run(listOf("hdiutil", "create", "-srcfolder", src.path, "-format", "UDZO", "-volname", "T", dmg.path))
        val extras = File(tmp, "extras").apply { mkdirs() }
        val b = File(extras, "b.txt").apply { writeText("beta") }
        val readme = File(extras, "Read me first.txt").apply { writeText("gamma") }

        addFilesToDmg(dmg, listOf(b, readme), ::run)

        val mount = File(tmp, "mnt").apply { mkdirs() }
        run(
            listOf(
                "hdiutil",
                "attach",
                dmg.path,
                "-readonly",
                "-nobrowse",
                "-noverify",
                "-noautoopen",
                "-mountpoint",
                mount.path,
            ),
        )
        try {
            assertEquals("alpha", File(mount, "a.txt").readText())
            assertEquals("beta", File(mount, "b.txt").readText())
            assertEquals("gamma", File(mount, "Read me first.txt").readText())
        } finally {
            run(listOf("hdiutil", "detach", mount.path))
        }
        assertTrue(dmg.isFile)
    }
}
