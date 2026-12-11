package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The fix-up tasks point at Compose's output layout by path, computed here
 * rather than read off the live jpackage task (which is not reachable from
 * inside another task's realization — see `DesktopPackagingPlugin`). Nothing
 * else checks these strings against reality until a packaging run silently
 * finds an empty directory and ships a daemon at mode 644, so they are pinned
 * here.
 */
class DesktopPackagingTargetTest {
    private fun target(
        name: String,
        osName: String = "Linux",
    ) = desktopPackagingTargets(osName).single { it.packagingTaskName == name }

    @Test
    fun debugAppImageLivesUnderMainAppPackageName() {
        assertEquals(
            "compose/binaries/main/app/KVN",
            target("createDistributable").outputPath("KVN", "Linux"),
        )
    }

    @Test
    fun releaseAppImageLivesUnderMainRelease() {
        assertEquals(
            "compose/binaries/main-release/app/KVN",
            target("createReleaseDistributable").outputPath("KVN", "Linux"),
        )
    }

    @Test
    fun appImagePathFollowsThePackageName() {
        assertEquals(
            "compose/binaries/main/app/Other Name",
            target("createDistributable").outputPath("Other Name", "Linux"),
        )
    }

    /**
     * The bug this parameter exists for: with no `.app`, the fix task looked
     * at a path that does not exist, returned quietly, and let a macOS build
     * ship `shoesd` at mode 644. Measured against a real
     * `:desktopApp:createDistributable` on macOS.
     */
    @Test
    fun macOsAppImageIsABundleDirectory() {
        assertEquals(
            "compose/binaries/main/app/KVN.app",
            target("createDistributable", "Mac OS X").outputPath("KVN", "Mac OS X"),
        )
        assertEquals(
            "compose/binaries/main-release/app/KVN.app",
            target("createReleaseDistributable", "Mac OS X").outputPath("KVN", "Mac OS X"),
        )
    }

    @Test
    fun onlyMacOsGetsTheBundleSuffix() {
        assertEquals(".app", appImageSuffix("Mac OS X"))
        assertEquals("", appImageSuffix("Linux"))
        assertEquals("", appImageSuffix("Windows 11"))
        assertEquals("", appImageSuffix(""))
    }

    @Test
    fun installerOutputIsAPerFormatDirectoryAndIgnoresThePackageName() {
        assertEquals("compose/binaries/main/deb", target("packageDeb").outputPath("KVN", "Linux"))
        assertEquals("compose/binaries/main/rpm", target("packageRpm").outputPath("KVN", "Linux"))
        assertEquals(
            "compose/binaries/main-release/deb",
            target("packageReleaseDeb").outputPath("KVN", "Linux"),
        )
        assertEquals(
            "compose/binaries/main-release/rpm",
            target("packageReleaseRpm").outputPath("KVN", "Linux"),
        )
    }

    @Test
    fun fixTaskNamesMatchTheOnesTheBuildAdvertises() {
        assertEquals("fixCreateDistributableExecuteBit", target("createDistributable").fixTaskName)
        assertEquals("fixCreateReleaseDistributableExecuteBit", target("createReleaseDistributable").fixTaskName)
        assertEquals("fixPackageDebExecuteBit", target("packageDeb").fixTaskName)
        assertEquals("fixPackageRpmExecuteBit", target("packageRpm").fixTaskName)
        assertEquals("fixPackageReleaseDebExecuteBit", target("packageReleaseDeb").fixTaskName)
        assertEquals("fixPackageReleaseRpmExecuteBit", target("packageReleaseRpm").fixTaskName)
    }

    /**
     * The release installers are the artifact a user actually gets; they were
     * the ones initially left unwired, shipping a non-executable daemon.
     */
    @Test
    fun bothBuildTypesOfBothLinuxInstallersAreCovered() {
        val installers = desktopPackagingTargets("Linux").filter { it.format != null }
        assertEquals(
            setOf("packageDeb", "packageRpm", "packageReleaseDeb", "packageReleaseRpm"),
            installers.map { it.packagingTaskName }.toSet(),
        )
        assertTrue(desktopPackagingTargets("Linux").all { it.fixTaskName != it.packagingTaskName })
    }

    /**
     * Both app-image tasks everywhere: the staging copy that drops the execute
     * bit is Compose's, not the platform's.
     */
    @Test
    fun everyHostFixesBothAppImages() {
        for (os in listOf("Linux", "Mac OS X", "Windows 11")) {
            assertEquals(
                setOf("createDistributable", "createReleaseDistributable"),
                desktopPackagingTargets(os).filter { it.format == null }.map { it.packagingTaskName }.toSet(),
                os,
            )
        }
    }

    /**
     * The other two installers hold the repaired app image as it is. A stray
     * `deb`/`rpm` target there would register a fix task for a packaging task
     * that never runs.
     */
    @Test
    fun onlyLinuxRegistersInstallerLevelFixes() {
        assertTrue(desktopPackagingTargets("Mac OS X").none { it.format != null })
        assertTrue(desktopPackagingTargets("Windows 11").none { it.format != null })
    }

    @Test
    fun everyTargetHasADistinctFixTask() {
        for (os in listOf("Linux", "Mac OS X", "Windows 11")) {
            val names = desktopPackagingTargets(os).map { it.fixTaskName }
            assertEquals(names.size, names.toSet().size, os)
        }
    }

    @Test
    fun theDaemonSitsWhereEachPlatformsAppImagePutsResources() {
        assertEquals("lib/app/resources/shoesd", appImageDaemonPath("shoesd", "Linux"))
        assertEquals("Contents/app/resources/shoesd", appImageDaemonPath("shoesd", "Mac OS X"))
        // No `lib/` on Windows: jpackage puts `app/` beside KVN.exe.
        assertEquals("app/resources/shoesd.exe", appImageDaemonPath("shoesd.exe", "Windows 11"))
    }

    @Test
    fun theDaemonIsAnExeOnlyOnWindows() {
        assertEquals("shoesd", daemonBinaryFileName("Linux"))
        assertEquals("shoesd", daemonBinaryFileName("Mac OS X"))
        assertEquals("shoesd.exe", daemonBinaryFileName("Windows 11"))
    }
}
