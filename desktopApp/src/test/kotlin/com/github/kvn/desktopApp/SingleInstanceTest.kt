package com.github.kvn.desktopApp

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A second launch must not become a second KVN: it asks the first for its
 * window and gets no claim of its own. A second claim from the same JVM takes
 * the same path a second process does -- the lock is already held -- so
 * these run without spawning one.
 */
class SingleInstanceTest {
    @Test
    fun aSecondClaimIsRefusedAndAsksTheFirstForItsWindow() {
        val dir = Files.createTempDirectory("kvn-instance")
        val first = assertNotNull(SingleInstance.acquire(dir))
        val shown = CountDownLatch(1)
        first.onActivation { shown.countDown() }

        assertNull(SingleInstance.acquire(dir), "a second copy must exit")

        // Generous: the JDK's watch service polls on macOS.
        assertTrue(shown.await(WATCH_TIMEOUT_S, TimeUnit.SECONDS), "the first copy was never asked to show its window")
    }

    @Test
    fun aDirectoryNobodyHoldsIsClaimed() {
        val dir = Files.createTempDirectory("kvn-instance")
        assertNotNull(SingleInstance.acquire(dir))
        assertTrue(Files.exists(dir.resolve(SingleInstance.LOCK_FILE)))
    }

    private companion object {
        const val WATCH_TIMEOUT_S = 20L
    }
}
