package com.github.kvn.desktopApp.vpn

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopPathsTest {
    private val noEnv: (String) -> String? = { null }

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
    fun fileNamesMatchTheIosAppGroupChannel() {
        val paths = DesktopPaths(Path("/tmp/x"))
        assertEquals("config.yaml", paths.configYaml.name)
        assertEquals("dns-servers.txt", paths.dnsServers.name)
        assertEquals(paths.root, paths.logDir)
    }

    @Test
    fun ensureExistsCreatesTheDirectory() {
        val root = Path(SystemTemporaryDirectory, "kvn-paths-${Random.nextInt()}")
        DesktopPaths(root).ensureExists()
        assertTrue(SystemFileSystem.metadataOrNull(root)?.isDirectory == true)
        SystemFileSystem.delete(root)
    }
}
