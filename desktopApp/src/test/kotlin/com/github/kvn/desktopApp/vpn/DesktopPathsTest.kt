package com.github.kvn.desktopApp.vpn

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopPathsTest {
    private val noEnv: (String) -> String? = { null }

    // Only ensureExistsCreatesTheDirectory touches the filesystem; the other
    // six tests are pure and never set this, so cleanUp is a no-op for them.
    private var tempDir: Path? = null

    @AfterTest
    fun cleanUp() {
        val dir = tempDir ?: return
        if (SystemFileSystem.metadataOrNull(dir) != null) {
            SystemFileSystem.list(dir).forEach { SystemFileSystem.delete(it, mustExist = false) }
        }
        SystemFileSystem.delete(dir, mustExist = false)
    }

    @Test
    fun macOsUsesApplicationSupport() {
        val root = DesktopPaths.resolveRoot("Mac OS X", "/Users/me", noEnv)
        assertEquals(Path("/Users/me/Library/Application Support/KVN"), root)
    }

    @Test
    fun windowsUsesAppData() {
        val root =
            DesktopPaths.resolveRoot("Windows 11", "C:\\Users\\me") {
                if (it == "APPDATA") "C:\\Users\\me\\AppData\\Roaming" else null
            }
        assertEquals(Path("C:\\Users\\me\\AppData\\Roaming", "KVN"), root)
    }

    @Test
    fun windowsWithoutAppDataFallsBackToHome() {
        val root = DesktopPaths.resolveRoot("Windows 11", "C:\\Users\\me", noEnv)
        assertEquals(Path("C:\\Users\\me", "KVN"), root)
    }

    @Test
    fun linuxHonoursXdgConfigHome() {
        val root =
            DesktopPaths.resolveRoot("Linux", "/home/me") {
                if (it == "XDG_CONFIG_HOME") "/home/me/.cfg" else null
            }
        assertEquals(Path("/home/me/.cfg", "kvn"), root)
    }

    @Test
    fun linuxDefaultsToDotConfig() {
        val root = DesktopPaths.resolveRoot("Linux", "/home/me", noEnv)
        assertEquals(Path("/home/me/.config/kvn"), root)
    }

    @Test
    fun linuxTreatsBlankXdgConfigHomeAsUnset() {
        // The XDG spec requires a blank value to be treated as unset, and
        // some shells do export it that way — Path("", "kvn") would
        // otherwise yield the relative path "kvn".
        val root =
            DesktopPaths.resolveRoot("Linux", "/home/me") {
                if (it == "XDG_CONFIG_HOME") "" else null
            }
        assertEquals(Path("/home/me/.config/kvn"), root)
    }

    @Test
    fun linuxTreatsRelativeXdgConfigHomeAsUnset() {
        val root =
            DesktopPaths.resolveRoot("Linux", "/home/me") {
                if (it == "XDG_CONFIG_HOME") "relative/path" else null
            }
        assertEquals(Path("/home/me/.config/kvn"), root)
    }

    @Test
    fun windowsTreatsBlankAppDataAsUnset() {
        val root =
            DesktopPaths.resolveRoot("Windows 11", "C:\\Users\\me") {
                if (it == "APPDATA") "" else null
            }
        assertEquals(Path("C:\\Users\\me", "KVN"), root)
    }

    @Test
    fun windowsTreatsRelativeAppDataAsUnset() {
        val root =
            DesktopPaths.resolveRoot("Windows 11", "C:\\Users\\me") {
                if (it == "APPDATA") "AppData\\Roaming" else null
            }
        assertEquals(Path("C:\\Users\\me", "KVN"), root)
    }

    @Test
    fun fileNamesMatchTheIosAppGroupChannel() {
        val paths = DesktopPaths(Path("/tmp/x"))
        assertEquals("config.yaml", paths.configYaml.name)
        assertEquals("dns-servers.txt", paths.dnsServers.name)
        assertEquals(paths.root, paths.logDir)
    }

    @Test
    fun ensureExistsCreatesTheDirectory() {
        val root = Path(SystemTemporaryDirectory, "kvn-paths-${Random.nextInt()}")
        tempDir = root
        DesktopPaths(root).ensureExists()
        assertTrue(SystemFileSystem.metadataOrNull(root)?.isDirectory == true)
    }

    @Test
    fun ensureExistsRestrictsTheDirectoryToOwnerOnly() {
        val root = Path(SystemTemporaryDirectory, "kvn-paths-perms-${Random.nextInt()}")
        tempDir = root
        DesktopPaths(root).ensureExists()

        val nioPath = Paths.get(root.toString())
        val posixView = Files.getFileAttributeView(nioPath, PosixFileAttributeView::class.java)
        assumeTrue("POSIX permissions unavailable on this filesystem", posixView != null)

        val permissions = Files.getPosixFilePermissions(nioPath)
        val groupOrWorldAccess =
            setOf(
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.GROUP_WRITE,
                PosixFilePermission.GROUP_EXECUTE,
                PosixFilePermission.OTHERS_READ,
                PosixFilePermission.OTHERS_WRITE,
                PosixFilePermission.OTHERS_EXECUTE,
            )
        assertTrue(
            permissions.none { it in groupOrWorldAccess },
            "expected an owner-only directory, got $permissions",
        )
    }
}
