package com.github.kvn.desktopApp.daemon

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DaemonPathsTest {
    private val noEnv: (String) -> String? = { null }

    @Test
    fun theUnixSocketIsWhereTheDaemonBindsIt() {
        // Matches shoesd's DEFAULT_SOCKET_PATH exactly. The socket is inside a
        // directory the daemon creates 0750 root:group, which is what closes
        // the window between the socket appearing and its mode being set — so
        // the directory is part of the path, not decoration.
        assertEquals("/var/run/shoesd/shoesd.sock", socketPathFor("Linux", noEnv))
        assertEquals("/var/run/shoesd/shoesd.sock", socketPathFor("Mac OS X", noEnv))
    }

    @Test
    fun theWindowsSocketIsUnderProgramFiles() {
        // Somewhere a standard user cannot create a directory, so nothing can
        // be listening there before the daemon is — see socketPathFor.
        val env = mapOf("ProgramFiles" to "D:\\Program Files")

        assertEquals("D:\\Program Files\\shoesd\\shoesd.sock", socketPathFor("Windows 11", env::get))
    }

    @Test
    fun anUnsetProgramFilesFallsBackToTheDefault() {
        assertEquals("C:\\Program Files\\shoesd\\shoesd.sock", socketPathFor("Windows 11", noEnv))
    }

    @Test
    fun aProgramFilesThatIsNotADrivePathIsNotTrusted() {
        // Relative would root the socket in the working directory; UNC would
        // put it on another machine.
        for (bad in listOf("", "Program Files", "\\\\server\\share")) {
            val env = mapOf("ProgramFiles" to bad)
            assertEquals("C:\\Program Files\\shoesd\\shoesd.sock", socketPathFor("Windows 11", env::get), bad)
        }
    }

    @Test
    fun aTrailingSeparatorDoesNotDoubleUp() {
        val env = mapOf("ProgramFiles" to "C:\\Program Files\\")

        assertEquals("C:\\Program Files\\shoesd\\shoesd.sock", socketPathFor("Windows 11", env::get))
    }

    @Test
    fun bundledResourceFindsAFileInTheResourcesDirAndNothingElse() {
        val key = "compose.application.resources.dir"
        val saved = System.getProperty(key)
        val dir = Files.createTempDirectory("kvn-resources")
        try {
            val script = Files.createFile(dir.resolve(UNINSTALL_SCRIPT))
            System.setProperty(key, dir.toString())

            assertEquals(script, DaemonPaths.bundledResource("uninstall.sh"))
            assertNull(DaemonPaths.bundledResource("missing"))

            System.clearProperty(key)
            assertNull(DaemonPaths.bundledResource("uninstall.sh"))
        } finally {
            if (saved == null) System.clearProperty(key) else System.setProperty(key, saved)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun theBinaryCarriesItsExtensionOnlyOnWindows() {
        assertEquals("shoesd", daemonBinaryNameFor("Linux"))
        assertEquals("shoesd", daemonBinaryNameFor("Mac OS X"))
        assertEquals("shoesd.exe", daemonBinaryNameFor("Windows 11"))
    }

    @Test
    fun theDaemonPlatformsAreTheThreeShoesShipsFor() {
        assertTrue(hasDaemon("Linux"))
        assertTrue(hasDaemon("Mac OS X"))
        assertTrue(hasDaemon("Windows 11"))
        assertFalse(hasDaemon("FreeBSD"))
    }

    @Test
    fun theBundledBinaryIsNamedForThisHost() {
        // Null off a packaged run; the name is what matters when it is not.
        val binary = DaemonPaths.bundledBinary()
        val expected = daemonBinaryNameFor(System.getProperty("os.name").orEmpty())
        if (binary != null) assertTrue(binary.endsWith(expected), "$binary")
    }
}
