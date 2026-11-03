package com.github.kvn.gradle

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

        addFilesToDmg(dmg, listOf(b, readme), exec = ::run)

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

    private class FakeHdiutil(
        private val failDetach: (attempt: Int, force: Boolean) -> Boolean,
    ) {
        var detaches = 0
        var forced = 0

        fun exec(command: List<String>) {
            when (command[1]) {
                "convert" -> File(command.last()).writeText("img")
                "detach" -> {
                    val force = "-force" in command
                    detaches++
                    if (force) forced++
                    if (failDetach(detaches, force)) error("resource busy")
                }
            }
        }
    }

    @Test
    fun `aBusyDetachIsRetriedAndTheDmgIsStillReplaced`() {
        val dmg = File(tmp, "x.dmg").apply { writeText("old") }
        val extra = File(tmp, "e.txt").apply { writeText("e") }
        val fake = FakeHdiutil { attempt, _ -> attempt == 1 }
        addFilesToDmg(dmg, listOf(extra), pause = {}, exec = fake::exec)
        assertEquals(2, fake.detaches)
        assertEquals("img", dmg.readText())
        assertEquals(listOf("x.dmg"), tmp.list { _, n -> n.endsWith(".dmg") || n.startsWith(".dmgwork") }!!.toList())
    }

    @Test
    fun `theCopyFailureSurvivesAFailingDetach`() {
        val dmg = File(tmp, "y.dmg").apply { writeText("old") }
        val missing = File(tmp, "missing.txt")
        val fake = FakeHdiutil { _, _ -> true }
        val thrown =
            assertFailsWith<java.nio.file.NoSuchFileException> {
                addFilesToDmg(dmg, listOf(missing), pause = {}, exec = fake::exec)
            }
        assertTrue(thrown.suppressed.isNotEmpty())
        assertEquals(1, fake.forced)
        assertEquals("old", dmg.readText())
    }

    @Test
    fun `aMountThatWillNotDetachIsNotDeletedThrough`() {
        val dmg = File(tmp, "z.dmg").apply { writeText("old") }
        val extra = File(tmp, "e2.txt").apply { writeText("e") }
        val fake = FakeHdiutil { _, _ -> true }
        val e =
            assertFailsWith<IllegalStateException> { addFilesToDmg(dmg, listOf(extra), pause = {}, exec = fake::exec) }
        assertTrue(e.message!!.contains(".dmgwork"))
        assertEquals("old", dmg.readText())
        assertTrue(tmp.listFiles { f -> f.name.startsWith(".dmgwork") }!!.isNotEmpty())
    }
}
