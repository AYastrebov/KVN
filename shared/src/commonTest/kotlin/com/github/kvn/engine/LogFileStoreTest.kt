package com.github.kvn.engine

import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readString
import kotlinx.io.writeString
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LogFileStoreTest {
    private val dir =
        Path(SystemTemporaryDirectory, "kvn-logtest-${Random.nextInt()}").also {
            SystemFileSystem.createDirectories(it)
        }

    @AfterTest
    fun cleanUp() {
        SystemFileSystem.list(dir).forEach { SystemFileSystem.delete(it, mustExist = false) }
        SystemFileSystem.delete(dir, mustExist = false)
    }

    private fun write(
        path: Path,
        text: String,
    ) {
        SystemFileSystem.sink(path, append = true).buffered().use { it.writeString(text) }
    }

    @Test
    fun `a missing log reads as empty rather than throwing`() {
        assertEquals("", LogFileStore(dir).tail())
    }

    @Test
    fun `a log below the cap does not rotate`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "x".repeat(100))

        assertFalse(store.rotateIfNeeded())
        assertEquals(1, store.segments().size)
    }

    @Test
    fun `a log above the cap rotates into segment one`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "a".repeat(2000))

        assertTrue(store.rotateIfNeeded())
        assertEquals(0, SystemFileSystem.metadataOrNull(store.currentPath())?.size ?: 0L)
        assertEquals("a".repeat(2000), readAll(Path(dir, "shoes.log.1")))
    }

    @Test
    fun `rotating twice replaces the previous segment rather than accumulating`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "old".repeat(1000))
        store.rotateIfNeeded()
        write(store.currentPath(), "new".repeat(1000))
        store.rotateIfNeeded()

        assertTrue(readAll(Path(dir, "shoes.log.1")).startsWith("new"))
        assertFalse(SystemFileSystem.exists(Path(dir, "shoes.log.2")))
    }

    @Test
    fun `a tail smaller than the file returns the end rather than the start`() {
        val store = LogFileStore(dir)
        write(store.currentPath(), "HEAD" + "-".repeat(500) + "TAIL")

        val tail = store.tail(maxBytes = 100)

        assertTrue(tail.endsWith("TAIL"), tail)
        assertFalse(tail.contains("HEAD"), tail)
    }

    @Test
    fun `a tail larger than the file returns the whole file`() {
        val store = LogFileStore(dir)
        write(store.currentPath(), "short")

        assertEquals("short", store.tail(maxBytes = 4096))
    }

    @Test
    fun `the last lines of a log cut by the read start at a whole line`() {
        val store = LogFileStore(dir)
        write(store.currentPath(), "first line\nsecond line\nthird line\n")

        // 28 bytes back from the end is the middle of "first line".
        assertEquals("line\nsecond line\nthird line\n", store.tail(maxBytes = 28))
        assertEquals("second line\nthird line\n", store.lastLines(maxBytes = 28))
    }

    @Test
    fun `the last lines of a log read whole keep its first line`() {
        val store = LogFileStore(dir)
        write(store.currentPath(), "first line\nsecond line\n")

        assertEquals("first line\nsecond line\n", store.lastLines(maxBytes = 4096))
    }

    @Test
    fun `the last lines of a missing log are empty`() {
        assertEquals("", LogFileStore(dir).lastLines(maxBytes = 4096))
    }

    @Test
    fun `a newest line longer than the read gives no lines and not a piece of it`() {
        val store = LogFileStore(dir)
        write(store.currentPath(), "short\n" + "x".repeat(200) + "\n")

        // Null and not "": the log is not empty, its newest line does not fit.
        assertNull(store.lastLines(maxBytes = 100))
    }

    @Test
    fun `clear truncates the current segment and drops the previous one`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "a".repeat(2000))
        store.rotateIfNeeded()
        write(store.currentPath(), "b".repeat(10))

        store.clear()

        // Truncated, not deleted: the engine may hold this inode open.
        assertTrue(SystemFileSystem.exists(store.currentPath()))
        assertEquals(0L, SystemFileSystem.metadataOrNull(store.currentPath())?.size)
        assertFalse(SystemFileSystem.exists(Path(dir, "shoes.log.1")))
    }

    @Test
    fun `segments lists newest first and skips what does not exist`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "a".repeat(2000))
        store.rotateIfNeeded()
        write(store.currentPath(), "b")

        assertEquals(listOf("shoes.log", "shoes.log.1"), store.segments().map { it.name })
    }

    @Test
    fun `segments omits a segment that exists but is empty`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "a".repeat(2000))
        store.rotateIfNeeded()

        // rotateIfNeeded leaves a zero-length current segment behind. Sharing
        // it would attach an empty file to the export; the viewer would show
        // nothing either way.
        assertEquals(listOf("shoes.log.1"), store.segments().map { it.name })

        store.clear()
        assertTrue(store.segments().isEmpty())
    }

    @Test
    fun `a tail is bounded in bytes rather than in characters`() {
        val store = LogFileStore(dir)
        // 2 bytes per character in UTF-8, so a char-based slice would return
        // twice the bytes asked for.
        write(store.currentPath(), "\u00e4".repeat(500))

        val tail = store.tail(maxBytes = 100)

        assertTrue(tail.encodeToByteArray().size <= 100, "got ${tail.encodeToByteArray().size} bytes")
        assertTrue(tail.isNotEmpty())
    }

    private fun readAll(path: Path): String = SystemFileSystem.source(path).buffered().use { it.readString() }
}
