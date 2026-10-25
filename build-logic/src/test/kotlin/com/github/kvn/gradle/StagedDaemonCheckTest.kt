package com.github.kvn.gradle

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The MSI's only daemon check runs before jpackage, against the staged
 * resources. A wrong staging path once read as "carries no shoesd.exe" over a
 * staging that had it, so a directory that is not there must say so.
 */
class StagedDaemonCheckTest {
    private val companions = listOf("wintun.dll")

    private fun staged(vararg files: String) =
        Files.createTempDirectory("staged").toFile().also { dir ->
            files.forEach { dir.resolve(it).writeText("") }
        }

    @Test
    fun aMissingDirectoryIsNamedAsSuch() {
        val absent = staged().resolve("not-staged")
        val failure =
            assertFailsWith<IllegalStateException> { checkStagedDaemon(absent, "shoesd.exe", true, companions) }
        assertTrue("does not exist" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun aMissingDirectoryIsNoDaemonWhenNoneIsRequired() {
        checkStagedDaemon(staged().resolve("not-staged"), "shoesd.exe", false, companions)
    }

    @Test
    fun aStagingWithoutTheDaemonIsRefused() {
        val failure =
            assertFailsWith<IllegalStateException> { checkStagedDaemon(staged(), "shoesd.exe", true, companions) }
        assertTrue("carries no shoesd.exe" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun aDaemonWithoutWintunIsRefused() {
        val failure =
            assertFailsWith<IllegalStateException> {
                checkStagedDaemon(staged("shoesd.exe"), "shoesd.exe", true, companions)
            }
        assertTrue("wintun.dll" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun aCompleteStagingPasses() {
        checkStagedDaemon(staged("shoesd.exe", "wintun.dll"), "shoesd.exe", true, companions)
    }
}
