package com.github.kvn.gradle

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The check that fails a packaging build whose bundled `shoesd` is not the
 * pinned release. It exists because a shoes bump once left the previous
 * daemon inside `KVN.app` with nothing in the build noticing.
 */
class DaemonVersionCheckTest {
    @Test
    fun theVersionIsReadOffShoesdsOwnLine() {
        assertEquals("0.8.2", reportedDaemonVersion("shoesd 0.8.2\n"))
        assertEquals("0.8.3", reportedDaemonVersion("shoesd v0.8.3"))
        assertEquals("0.9.0-rc1", reportedDaemonVersion("warning: something\nshoesd 0.9.0-rc1\n"))
    }

    @Test
    fun outputWithoutAVersionLineReportsNone() {
        assertNull(reportedDaemonVersion(""))
        assertNull(reportedDaemonVersion("error: unknown option --version"))
        assertNull(reportedDaemonVersion("shoes 0.8.2"))
    }

    @Test
    fun thePinnedReleaseIsNoProblemWithOrWithoutItsTagPrefix() {
        assertNull(daemonVersionProblem("The staged daemon", "shoesd 0.8.2\n", "0.8.2"))
        assertNull(daemonVersionProblem("The staged daemon", "shoesd 0.8.2\n", "v0.8.2"))
    }

    /** The case that shipped: staging at the new release, the image at the old one. */
    @Test
    fun aStaleDaemonNamesBothVersionsAndTheWayOut() {
        val problem = assertNotNull(daemonVersionProblem("The daemon in KVN.app", "shoesd 0.8.1\n", "0.8.2"))
        assertTrue("shoesd 0.8.1" in problem, problem)
        assertTrue("pins shoes 0.8.2" in problem, problem)
        assertTrue(":downloadShoesDaemon" in problem, problem)
        assertTrue(LOCAL_DAEMON_PROPERTY in problem, problem)
    }

    @Test
    fun aBinaryThatPrintsNoVersionIsAProblemNotAPass() {
        val problem = assertNotNull(daemonVersionProblem("The staged daemon", "", "0.8.2"))
        assertTrue("did not report a version" in problem, problem)
    }

    @Test
    fun aLocalDaemonIsInstalledAloneUnderTheExpectedNameAndExecutable() {
        val work = Files.createTempDirectory("local-daemon").toFile()
        val built = work.resolve("target-shoesd").apply { writeText("#!/bin/sh\n") }
        val target = work.resolve("daemon/macos").apply { mkdirs() }
        target.resolve("stale-shoesd").writeText("old")

        val installed = installLocalFile(built, target, "shoesd", work.resolve("scratch"))

        assertEquals(target.resolve("shoesd"), installed)
        assertEquals(listOf("shoesd"), target.list()?.toList())
        assertTrue(installed.canExecute())
        work.deleteRecursively()
    }

    /** Pointed at the daemon already installed — the obvious way to "bundle what is there" — it survives. */
    @Test
    fun aLocalDaemonAlreadyInTheInstallDirectoryIsNotDeletedFirst() {
        val work = Files.createTempDirectory("local-daemon").toFile()
        val target = work.resolve("daemon/macos").apply { mkdirs() }
        val inPlace = target.resolve("shoesd").apply { writeText("local build") }

        val installed = installLocalFile(inPlace, target, "shoesd", work.resolve("scratch"))

        assertEquals("local build", installed.readText())
        assertTrue(installed.canExecute())
        work.deleteRecursively()
    }

    @Test
    fun aLocalDaemonThatIsNotThereFailsSayingSo() {
        val work = Files.createTempDirectory("local-daemon").toFile()
        val error =
            assertFailsWith<IllegalStateException> {
                installLocalFile(work.resolve("missing"), work.resolve("daemon"), "shoesd", work.resolve("scratch"))
            }
        assertTrue(LOCAL_DAEMON_PROPERTY in error.message.orEmpty(), error.message)
        work.deleteRecursively()
    }
}
