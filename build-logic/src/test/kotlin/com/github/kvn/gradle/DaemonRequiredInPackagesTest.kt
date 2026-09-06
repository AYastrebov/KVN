package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A packaged KVN with no `shoesd` inside runs `SimulatedEngine` — it reports
 * Connected and tunnels nothing — so on the platform whose layout the fix-up
 * tasks understand, a missing daemon must fail the build rather than warn.
 * On the platforms whose layout they do *not* understand, asserting would fail
 * a perfectly good build, which is the other half of this rule.
 */
class DaemonRequiredInPackagesTest {
    @Test
    fun linuxRequiresTheDaemon() {
        assertTrue(daemonRequiredInPackages("Linux"))
    }

    @Test
    fun macOsDoesNotBecauseItsAppImageLayoutDiffers() {
        assertFalse(daemonRequiredInPackages("Mac OS X"))
    }

    @Test
    fun windowsDoesNotBecauseItHasNoDaemonAtAll() {
        assertFalse(daemonRequiredInPackages("Windows 11"))
        assertFalse(daemonRequiredInPackages(""))
    }

    /**
     * The rule agrees with [daemonAssetName]: every host that requires a
     * bundled daemon has an asset to bundle. The converse does not hold —
     * macOS has an asset but a different app-image layout.
     */
    @Test
    fun everyHostThatRequiresADaemonHasOneToDownload() {
        for (arch in listOf("aarch64", "amd64", "x86_64")) {
            assertTrue(
                daemonAssetName("Linux", arch) != null,
                "Linux/$arch requires a daemon but has no release asset",
            )
        }
    }

    @Test
    fun theRefusalNamesTheArtifactAndTheDaemon() {
        assertFalse(runCatching { checkDaemonNotRequired(false, "kvn-1.0.0.rpm", "shoesd") }.isFailure)
        val message =
            runCatching { checkDaemonNotRequired(true, "kvn-1.0.0.rpm", "shoesd") }
                .exceptionOrNull()
                ?.message
                ?: fail("a required daemon that is missing must fail the build")
        assertTrue("kvn-1.0.0.rpm" in message)
        assertTrue("shoesd" in message)
        assertTrue("downloadShoesDaemon" in message)
    }

    @Test
    fun daemonPathsFollowTheAppImageLayout() {
        assertEquals("lib/app/resources/shoesd", appImageDaemonPath("shoesd"))
        assertEquals("/opt/kvn/lib/app/resources/shoesd", installedDaemonPath("/opt/kvn", "shoesd"))
        assertEquals("/opt/kvn/lib/app/resources/shoesd", installedDaemonPath("/opt/kvn/", "shoesd"))
    }
}
