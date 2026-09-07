package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A packaged KVN with no `shoesd` inside runs `SimulatedEngine` — it reports
 * Connected and tunnels nothing — so on every platform that has a daemon to
 * bundle, a missing one must fail the build rather than warn. Windows has no
 * daemon at all, so asserting there would fail a perfectly good build, which
 * is the other half of this rule.
 */
class DaemonRequiredInPackagesTest {
    @Test
    fun linuxRequiresTheDaemon() {
        assertTrue(daemonRequiredInPackages("Linux"))
    }

    /**
     * macOS was excluded while [appImageDaemonPath] knew only the Linux
     * layout. Now that it knows both, the exclusion would only mean a macOS
     * build shipping a daemon-less app in silence.
     */
    @Test
    fun macOsRequiresTheDaemonToo() {
        assertTrue(daemonRequiredInPackages("Mac OS X"))
    }

    @Test
    fun windowsDoesNotBecauseItHasNoDaemonAtAll() {
        assertFalse(daemonRequiredInPackages("Windows 11"))
        assertFalse(daemonRequiredInPackages(""))
    }

    /**
     * The rule agrees with [daemonAssetName]: every host that requires a
     * bundled daemon has an asset to bundle. macOS ships only arm64, which is
     * why the loop is per-OS rather than a cross product.
     */
    @Test
    fun everyHostThatRequiresADaemonHasOneToDownload() {
        for (arch in listOf("aarch64", "amd64", "x86_64")) {
            assertTrue(
                daemonAssetName("Linux", arch) != null,
                "Linux/$arch requires a daemon but has no release asset",
            )
        }
        assertTrue(
            daemonAssetName("Mac OS X", "aarch64") != null,
            "macOS/aarch64 requires a daemon but has no release asset",
        )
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

    /**
     * Both strings were read off a real app image built by
     * `:desktopApp:createDistributable`, one per platform. macOS wraps the
     * layout in `Contents/`; nothing but a build says so.
     */
    @Test
    fun daemonPathsFollowTheAppImageLayout() {
        assertEquals("lib/app/resources/shoesd", appImageDaemonPath("shoesd", "Linux"))
        assertEquals("Contents/app/resources/shoesd", appImageDaemonPath("shoesd", "Mac OS X"))
    }

    /** Only Linux packages install an app image to a path, so this is Linux's. */
    @Test
    fun theInstalledPathIsTheLinuxLayoutRootedAtTheInstallDir() {
        assertEquals("/opt/kvn/lib/app/resources/shoesd", installedDaemonPath("/opt/kvn", "shoesd"))
        assertEquals("/opt/kvn/lib/app/resources/shoesd", installedDaemonPath("/opt/kvn/", "shoesd"))
    }
}
