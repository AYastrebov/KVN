package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The tasks that get `prepareAppResources`' output as a declared input,
 * because Compose does not fingerprint it and a new daemon alone otherwise
 * leaves them up to date with the previous one inside. A task missing here
 * packages a stale `shoesd` on that host; one listed that does not exist is
 * harmless but would mean the list has drifted from Compose's names.
 */
class AppResourcesReadersTest {
    @Test
    fun macOsAppImagesReadTheStaging() {
        assertEquals(
            setOf("createDistributable", "createReleaseDistributable"),
            appResourcesReaders("Mac OS X"),
        )
    }

    @Test
    fun linuxPackagesReadTheStagingThemselves() {
        assertEquals(
            setOf(
                "createDistributable",
                "createReleaseDistributable",
                "packageDeb",
                "packageRpm",
                "packageReleaseDeb",
                "packageReleaseRpm",
            ),
            appResourcesReaders("Linux"),
        )
    }

    @Test
    fun windowsMsisReadTheStagingThemselves() {
        assertEquals(
            setOf("createDistributable", "createReleaseDistributable", "packageMsi", "packageReleaseMsi"),
            appResourcesReaders("Windows 11"),
        )
    }
}
