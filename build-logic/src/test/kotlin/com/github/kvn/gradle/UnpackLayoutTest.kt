package com.github.kvn.gradle

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The payload rule, tested without a download.
 *
 * Two asset shapes exist and both are real: the release zips wrap their
 * contents in a directory, and the daemon tarball is one bare executable at
 * the root. A rule that only knows the first is why this task could not
 * install the daemon.
 */
class UnpackLayoutTest {
    private fun staging(): File = Files.createTempDirectory("kvn-unpack-test").toFile()

    @Test
    fun aSingleWrappingDirectoryIsThePayload() {
        val root = staging()
        val wrapped = File(root, "shoes-macos-arm64").apply { mkdirs() }
        File(wrapped, "shoes").writeText("binary")

        assertEquals(wrapped, payloadOf(root))
    }

    @Test
    fun aSingleBareFileIsThePayload() {
        val root = staging()
        val binary = File(root, "shoesd").apply { writeText("binary") }

        assertEquals(binary, payloadOf(root))
    }

    @Test
    fun anEmptyArchiveIsAnError() {
        val root = staging()

        val failure = runCatching { payloadOf(root) }.exceptionOrNull()
        assertEquals(true, failure?.message?.contains("exactly one"), "${failure?.message}")
    }

    @Test
    fun twoEntriesAreAnError() {
        val root = staging()
        File(root, "one").writeText("a")
        File(root, "two").writeText("b")

        val failure = runCatching { payloadOf(root) }.exceptionOrNull()
        assertEquals(true, failure?.message?.contains("exactly one"), "${failure?.message}")
    }
}
