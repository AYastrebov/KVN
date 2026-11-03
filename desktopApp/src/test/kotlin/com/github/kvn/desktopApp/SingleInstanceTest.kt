package com.github.kvn.desktopApp

import java.io.BufferedReader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A second launch must not become a second KVN: it asks the first for its
 * window and gets no claim of its own.
 *
 * The cross-process tests are the ones that matter -- a second KVN is a second
 * process, where the lock comes back null rather than throwing, and the claim
 * must end with the process that held it. They start [SingleInstanceOwner] in
 * a child JVM on this test's own classpath.
 */
class SingleInstanceTest {
    private var owner: Process? = null

    @AfterTest
    fun stopOwner() {
        owner?.destroyForcibly()?.waitFor(PROCESS_TIMEOUT_S, TimeUnit.SECONDS)
    }

    @Test
    fun aSecondClaimInTheSameJvmIsRefusedAndAsksTheFirstForItsWindow() {
        val dir = Files.createTempDirectory("kvn-instance")
        val first = assertNotNull(SingleInstance.acquire(dir))
        val shown = CountDownLatch(1)
        first.onActivation { shown.countDown() }

        assertNull(SingleInstance.acquire(dir), "a second copy must exit")

        // Generous: the JDK's watch service polls on macOS.
        assertTrue(shown.await(WATCH_TIMEOUT_S, TimeUnit.SECONDS), "the first copy was never asked to show its window")
    }

    /** The end of an uninstall that removed the user's data: the lock goes, then the directory. */
    @Test
    fun releasingAfterAnUninstallFreesTheLockAndRemovesTheDirectory() {
        val parent = Files.createTempDirectory("kvn-instance")
        val dir = Files.createDirectories(parent.resolve("KVN"))
        val claim = assertNotNull(SingleInstance.acquire(dir))
        // Written after uninstall.sh ran: the running app logs on.
        Files.writeString(dir.resolve("kvn.log"), "late line")
        val outside = Files.writeString(parent.resolve("outside"), "x")
        Files.createSymbolicLink(dir.resolve("link"), outside)

        claim.releaseAndRemoveDirectory()

        assertFalse(Files.exists(dir), "the KVN directory must be gone")
        assertTrue(Files.exists(outside), "a link out of the directory must not be followed")
        Files.createDirectories(dir)
        assertNotNull(SingleInstance.acquire(dir), "the lock must have been released")
    }

    @Test
    fun anotherProcessHoldingTheClaimExcludesThisOneAndHearsTheRequest() {
        val dir = Files.createTempDirectory("kvn-instance")
        val (process, lines) = startOwner(dir)

        assertNull(SingleInstance.acquire(dir), "a live owner in another process must exclude this one")
        assertTrue(lines.awaitLine(SingleInstanceOwner.ACTIVATED), "the owner never heard the request for its window")
        assertTrue(process.isAlive, "asking for the window must not end the owner")
    }

    @Test
    fun theClaimEndsWithTheProcessThatHeldIt() {
        val dir = Files.createTempDirectory("kvn-instance")
        val (process, _) = startOwner(dir)
        assertNull(SingleInstance.acquire(dir), "held while the owner lives")

        // Killed, not asked: a crashed or force-closed KVN must not leave a
        // stale claim that stops the next launch from starting at all.
        process.destroyForcibly()
        assertTrue(process.waitFor(PROCESS_TIMEOUT_S, TimeUnit.SECONDS), "the owner did not exit")

        // At once, with no retry of the test's own: Windows releases a dead
        // process's lock asynchronously, ~50 ms after the kill, and a relaunch
        // in that window must still start rather than exit.
        assertNotNull(SingleInstance.acquire(dir), "a launch right after the owner died must take over")
    }

    @Test
    fun aDirectoryNobodyHoldsIsClaimed() {
        val dir = Files.createTempDirectory("kvn-instance")
        assertNotNull(SingleInstance.acquire(dir))
        assertTrue(Files.exists(dir.resolve(SingleInstance.LOCK_FILE)))
    }

    /** Starts the owner and waits until it holds the claim. */
    private fun startOwner(dir: Path): Pair<Process, BufferedReader> {
        val java =
            ProcessHandle
                .current()
                .info()
                .command()
                .orElse("java")
        // Through an argument file: the test classpath is longer than the
        // 32K characters a Windows command line may hold. Quoted, with the
        // separators turned forward, which the launcher accepts on Windows
        // and which needs no escaping inside the quotes.
        val classpath = System.getProperty("java.class.path").replace('\\', '/')
        val argFile = Files.createTempFile("kvn-owner", ".args")
        Files.writeString(argFile, "-cp \"$classpath\"")
        val process =
            ProcessBuilder(java, "@$argFile", SingleInstanceOwner::class.java.name, dir.toString())
                .redirectErrorStream(true)
                .start()
        owner = process
        val lines = process.inputStream.bufferedReader()
        assertTrue(lines.awaitLine(SingleInstanceOwner.HELD), "the owner never took the claim")
        return process to lines
    }

    /** Reads until [line] arrives, on a thread so a silent child cannot hang the test. */
    private fun BufferedReader.awaitLine(line: String): Boolean {
        val seen = CountDownLatch(1)
        val reader =
            Thread {
                // A closed stream (the child gone) ends the sequence; an
                // IOException there is the same answer, so it is swallowed.
                val found = runCatching { generateSequence(::readLine).any { it == line } }.getOrDefault(false)
                if (found) seen.countDown()
            }
        reader.isDaemon = true
        reader.start()
        return seen.await(WATCH_TIMEOUT_S, TimeUnit.SECONDS)
    }

    private companion object {
        const val WATCH_TIMEOUT_S = 20L
        const val PROCESS_TIMEOUT_S = 10L
    }
}

/**
 * The first KVN, in a process of its own: claims the directory in `args[0]`,
 * says so, reports each request for its window, and lives until killed.
 */
object SingleInstanceOwner {
    const val HELD = "held"
    const val ACTIVATED = "activated"

    @JvmStatic
    fun main(args: Array<String>) {
        val claim = SingleInstance.acquire(Path.of(args[0])) ?: error("the directory was already claimed")
        claim.onActivation {
            println(ACTIVATED)
            System.out.flush()
        }
        println(HELD)
        System.out.flush()
        Thread.sleep(Long.MAX_VALUE)
    }
}
