package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Compose's `prepareAppResources` only syncs `common`, `<os>` and
 * `<os>-<arch>` subdirectories of `appResourcesRootDir` — a file at the root
 * is invisible to it. This is the rule that decides where `downloadShoesDaemon`
 * must install `shoesd` so jpackage actually bundles it.
 */
class DaemonResourceSubdirTest {
    @Test
    fun linuxGetsTheLinuxSubdir() {
        assertEquals("linux", daemonResourceSubdir("Linux"))
    }

    @Test
    fun macOsGetsTheMacosSubdir() {
        assertEquals("macos", daemonResourceSubdir("Mac OS X"))
    }

    @Test
    fun windowsGetsTheWindowsSubdir() {
        // Ready before the asset is: the subdirectory only has to agree with
        // Compose's own `Os.getId()` once there is something to put in it.
        assertEquals("windows", daemonResourceSubdir("Windows 11"))
    }

    @Test
    fun anOsWithNoDaemonHasNoSubdir() {
        assertNull(daemonResourceSubdir("FreeBSD"))
    }
}
