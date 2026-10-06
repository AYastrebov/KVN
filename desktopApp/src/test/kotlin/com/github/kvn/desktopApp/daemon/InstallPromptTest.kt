package com.github.kvn.desktopApp.daemon

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InstallPromptTest {
    @Test
    fun offersOnLinuxWithNoSocketAndABundledBinary() {
        assertTrue(shouldOfferInstall("Linux", socketExists = false, bundledBinaryPresent = true))
    }

    @Test
    fun offersOnMacOsWithNoSocketAndABundledBinary() {
        assertTrue(shouldOfferInstall("Mac OS X", socketExists = false, bundledBinaryPresent = true))
    }

    @Test
    fun staysQuietWhenTheDaemonIsAlreadyInstalled() {
        assertFalse(shouldOfferInstall("Linux", socketExists = true, bundledBinaryPresent = true))
    }

    @Test
    fun staysQuietInADevelopmentRunWithNothingToInstall() {
        // `./gradlew run` sets no resources directory, so there is no binary.
        // Offering an install that cannot succeed is worse than saying nothing.
        assertFalse(shouldOfferInstall("Linux", socketExists = false, bundledBinaryPresent = false))
    }

    @Test
    fun offersOnWindowsWithNoSocketAndABundledBinary() {
        assertTrue(shouldOfferInstall("Windows 11", socketExists = false, bundledBinaryPresent = true))
    }

    @Test
    fun staysQuietOnAnOsWithNoDaemon() {
        assertFalse(shouldOfferInstall("FreeBSD", socketExists = false, bundledBinaryPresent = true))
    }
}
