package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A packaged KVN with no `shoesd` inside runs `SimulatedEngine` — it reports
 * Connected and tunnels nothing — so on every platform that has a daemon to
 * bundle, a missing one must fail the build rather than warn. That is now all
 * three desktop platforms; an OS with no daemon at all is the other half of
 * this rule, since asserting there would fail a perfectly good build.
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

    /**
     * The app drives a daemon on Windows, so an MSI without one is the same
     * fake VPN as a daemon-less `.deb`. Satisfiable since shoes 0.5.2, which
     * published the asset; before that it failed every MSI build, which was
     * the intended outcome rather than an oversight.
     */
    @Test
    fun windowsRequiresTheDaemonToo() {
        assertTrue(daemonRequiredInPackages("Windows 11"))
    }

    @Test
    fun anOsWithNoDaemonDoesNot() {
        assertFalse(daemonRequiredInPackages("FreeBSD"))
        assertFalse(daemonRequiredInPackages(""))
    }

    /**
     * On every architecture that ships a `shoesd`, the two rules agree: the
     * host requires a daemon and has one to download.
     */
    @Test
    fun everySupportedArchitectureHasADaemonToDownload() {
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
        for (arch in listOf("aarch64", "amd64", "x86_64")) {
            assertTrue(
                daemonAssetName("Windows 11", arch) != null,
                "Windows/$arch requires a daemon but has no release asset",
            )
        }
    }

    /**
     * The converse does *not* hold, and pinning that here is the point: a host
     * can require a daemon and have no asset for its architecture — an Intel
     * Mac, or a Linux architecture outside x86_64/arm64. Packaging fails there,
     * and that is the intended outcome, not an oversight. Relaxing
     * [daemonRequiredInPackages] to follow [daemonAssetName] would turn that
     * loud failure into a daemon-less app that reports Connected and carries
     * nothing, which is precisely what the check exists to refuse.
     *
     * Left as a test rather than a comment because the tempting "fix" is a
     * one-line change that reads like a tightening.
     */
    @Test
    fun aHostWithNoAssetForItsArchitectureStillRequiresADaemonAndSoFailsPackaging() {
        assertTrue(daemonRequiredInPackages("Mac OS X"))
        assertEquals(null, daemonAssetName("Mac OS X", "x86_64"))
        assertTrue(daemonRequiredInPackages("Linux"))
        assertEquals(null, daemonAssetName("Linux", "riscv64"))
        assertTrue(
            runCatching { checkDaemonNotRequired(true, "KVN.app", "shoesd") }.isFailure,
            "packaging on such a host must fail rather than ship a daemon-less app",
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
