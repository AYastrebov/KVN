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
    private fun target(name: String) = desktopPackagingTargets().single { it.packagingTaskName == name }

    @Test
    fun debugAppImageLivesUnderMainAppPackageName() {
        assertEquals(
            "compose/binaries/main/app/KVN",
            target("createDistributable").outputPath("KVN"),
        )
    }

    @Test
    fun releaseAppImageLivesUnderMainRelease() {
        assertEquals(
            "compose/binaries/main-release/app/KVN",
            target("createReleaseDistributable").outputPath("KVN"),
        )
    }

    @Test
    fun appImagePathFollowsThePackageName() {
        assertEquals(
            "compose/binaries/main/app/Other Name",
            target("createDistributable").outputPath("Other Name"),
        )
    }

    @Test
    fun installerOutputIsAPerFormatDirectoryAndIgnoresThePackageName() {
        assertEquals("compose/binaries/main/deb", target("packageDeb").outputPath("KVN"))
        assertEquals("compose/binaries/main/rpm", target("packageRpm").outputPath("KVN"))
        assertEquals("compose/binaries/main-release/deb", target("packageReleaseDeb").outputPath("KVN"))
        assertEquals("compose/binaries/main-release/rpm", target("packageReleaseRpm").outputPath("KVN"))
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
        val installers = desktopPackagingTargets().filter { it.format != null }
        assertEquals(
            setOf("packageDeb", "packageRpm", "packageReleaseDeb", "packageReleaseRpm"),
            installers.map { it.packagingTaskName }.toSet(),
        )
        assertTrue(desktopPackagingTargets().all { it.fixTaskName != it.packagingTaskName })
    }

    @Test
    fun everyTargetHasADistinctFixTask() {
        val names = desktopPackagingTargets().map { it.fixTaskName }
        assertEquals(names.size, names.toSet().size)
    }
}
