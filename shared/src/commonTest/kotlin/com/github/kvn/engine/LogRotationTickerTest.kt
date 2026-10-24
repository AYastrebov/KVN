package com.github.kvn.engine

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.writeString
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LogRotationTickerTest {
    private val dir =
        Path(SystemTemporaryDirectory, "kvn-ticker-${Random.nextInt()}").also {
            SystemFileSystem.createDirectories(it)
        }
    private val store = LogFileStore(dir, segmentBytes = 16)
    private val repointed = mutableListOf<Path>()
    private val ticker = LogRotationTicker(store, repoint = { repointed += it }, intervalMs = 1_000)

    @AfterTest
    fun cleanUp() {
        SystemFileSystem.list(dir).forEach { SystemFileSystem.delete(it, mustExist = false) }
        SystemFileSystem.delete(dir, mustExist = false)
    }

    private fun append(text: String) {
        SystemFileSystem.sink(store.currentPath(), append = true).buffered().use { it.writeString(text) }
    }

    @Test
    fun `nothing to rotate means no repoint`() {
        append("short")
        assertFalse(ticker.rotateIfNeeded())
        assertTrue(repointed.isEmpty())
    }

    @Test
    fun `an outgrown segment is rotated and the engine re-pointed at the fresh one`() {
        append("more than sixteen bytes of log")
        assertTrue(ticker.rotateIfNeeded())
        assertEquals(listOf(store.currentPath()), repointed)
        assertEquals(1, store.segments().size, "only the previous segment holds bytes now")
    }

    @Test
    fun `the loop checks on its interval`() =
        runTest {
            append("more than sixteen bytes of log")
            val job = ticker.start(backgroundScope)
            advanceTimeBy(999)
            assertTrue(repointed.isEmpty(), "not before the first tick")
            advanceTimeBy(2)
            assertEquals(1, repointed.size)
            job.cancel()
        }
}
