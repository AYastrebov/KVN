package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * wintun.dll is per-architecture, comes from a zip with a fixed layout, and
 * must land where Compose stages it. Each of those is a string nothing else
 * checks until an installer is built and `shoesd install` fails on a user's
 * machine.
 */
class WintunTest {
    @Test
    fun onlyAWindowsHostFetchesIt() {
        assertNull(wintunArch("Linux", "amd64"))
        assertNull(wintunArch("Mac OS X", "aarch64"))
    }

    @Test
    fun theJvmArchitectureMapsToTheZipsDirectory() {
        assertEquals("amd64", wintunArch("Windows 11", "amd64"))
        assertEquals("arm64", wintunArch("Windows 11", "aarch64"))
        // Better than guessing amd64 and shipping a DLL that cannot load.
        assertNull(wintunArch("Windows 11", "x86"))
    }

    /** Compose's own target ids, which `prepareAppResources` syncs. */
    @Test
    fun itLandsInComposesArchitectureSubdirectory() {
        assertEquals("windows-x64", wintunResourceSubdir("amd64"))
        assertEquals("windows-arm64", wintunResourceSubdir("arm64"))
    }

    /** The official zip's layout, measured on wintun-0.14.1.zip. */
    @Test
    fun theZipLayoutIsTheOfficialOne() {
        assertEquals("wintun/bin/amd64/wintun.dll", wintunDllPath("amd64"))
        assertEquals("wintun/LICENSE.txt", WINTUN_LICENSE_PATH)
    }

    @Test
    fun thePinIsAFullSha256() {
        assertTrue(Regex("[0-9a-f]{64}").matches(WINTUN_SHA256), WINTUN_SHA256)
        assertTrue(WINTUN_URL.startsWith("https://www.wintun.net/builds/"), WINTUN_URL)
    }

    @Test
    fun onlyWindowsNeedsItStagedBesideTheDaemon() {
        assertEquals(listOf("wintun.dll"), stagedDaemonCompanions("Windows 11"))
        assertTrue(stagedDaemonCompanions("Linux").isEmpty())
        assertTrue(stagedDaemonCompanions("Mac OS X").isEmpty())
    }
}
