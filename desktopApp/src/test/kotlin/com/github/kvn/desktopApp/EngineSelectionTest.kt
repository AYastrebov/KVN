package com.github.kvn.desktopApp

import com.github.kvn.desktopApp.daemon.ShoesDaemonEngine
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.SimulatedEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The one place that branches on the operating system. Asserted so that a
 * second branch elsewhere has to argue with a test.
 */
class EngineSelectionTest {
    // `InjectDispatcher` is about *production* code taking its dispatcher as a
    // parameter; this is test-only, and `Unconfined` is exactly the dispatcher
    // this test wants — `selectEngine` must not block waiting for one.
    @Suppress("InjectDispatcher")
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    /** Never written to here: constructing an engine touches no file. */
    private val paths = DesktopPaths(Path(SystemTemporaryDirectory, "kvn-select-${Random.nextInt()}"))

    @Test
    fun aTransportThatCannotOpenFallsBackInsteadOfKillingTheApp() {
        // DaemonChannel.open throws when Netty loaded no native Unix-socket
        // transport for this host. That runs inside main(), before there is a
        // window, so an uncaught throw means the app never opens at all — the
        // user cannot even reach the logs to find out why. A daemon problem
        // must not be an app problem.
        val engine =
            selectEngine(
                "Linux",
                socketExists = true,
                scope = scope,
                paths = paths,
                openChannel = { error("no native transport for this architecture") },
            )

        assertIs<SimulatedEngine>(engine)
    }

    @Test
    fun linuxWithADaemonGetsTheRealEngine() {
        assertIs<ShoesDaemonEngine>(selectEngine("Linux", socketExists = true, scope = scope, paths = paths))
    }

    @Test
    fun macOsWithADaemonGetsTheRealEngine() {
        assertIs<ShoesDaemonEngine>(selectEngine("Mac OS X", socketExists = true, scope = scope, paths = paths))
    }

    @Test
    fun linuxWithoutADaemonFallsBackToTheSimulation() {
        // Not an error: the app must open so it can offer to install one.
        assertIs<SimulatedEngine>(selectEngine("Linux", socketExists = false, scope = scope, paths = paths))
    }

    @Test
    fun macOsWithoutADaemonFallsBackToTheSimulation() {
        assertIs<SimulatedEngine>(selectEngine("Mac OS X", socketExists = false, scope = scope, paths = paths))
    }

    @Test
    fun windowsWithADaemonGetsTheRealEngine() {
        // Same protocol, same kind of socket: AF_UNIX, opened through the JDK
        // rather than a native Netty transport.
        assertIs<ShoesDaemonEngine>(selectEngine("Windows 11", socketExists = true, scope = scope, paths = paths))
    }

    @Test
    fun windowsWithoutADaemonFallsBackToTheSimulation() {
        assertIs<SimulatedEngine>(selectEngine("Windows 11", socketExists = false, scope = scope, paths = paths))
    }

    @Test
    fun anOsWithNoDaemonIsSimulatedEvenWithASocket() {
        // No shoesd exists for it, so whatever is listening at that path is
        // not ours to send a config to.
        assertIs<SimulatedEngine>(selectEngine("FreeBSD", socketExists = true, scope = scope, paths = paths))
    }

    /**
     * A fake clock and a fake sleep, so the wait is exercised at its real
     * boundaries rather than at whatever the machine happened to do. `sleep`
     * advances the clock instead of the thread — no test here takes ten
     * seconds, or any time at all.
     */
    private class FakeClock {
        var nowMs = 0L
        var sleeps = 0

        fun sleep(ms: Long) {
            nowMs += ms
            sleeps++
        }
    }

    @Test
    fun aSocketThatIsAlreadyThereIsNotWaitedFor() {
        val clock = FakeClock()

        val appeared =
            awaitDaemonSocket(
                elapsedMs = { clock.nowMs },
                sleep = clock::sleep,
                socketExists = { true },
            )

        assertTrue(appeared)
        assertEquals(0, clock.sleeps, "an already-listening daemon must not cost a single poll")
    }

    @Test
    fun aSocketThatAppearsLateIsStillFound() {
        // `systemctl enable --now` returns once the unit is started, not once
        // it has bound anything, so the first look is expected to miss.
        val clock = FakeClock()

        val appeared =
            awaitDaemonSocket(
                elapsedMs = { clock.nowMs },
                sleep = clock::sleep,
                socketExists = { clock.nowMs >= 300 },
            )

        assertTrue(appeared)
        assertEquals(3, clock.sleeps)
    }

    @Test
    fun aSocketThatNeverAppearsGivesUpAtTheDeadline() {
        val clock = FakeClock()

        val appeared =
            awaitDaemonSocket(
                timeoutMs = 1000,
                intervalMs = 100,
                elapsedMs = { clock.nowMs },
                sleep = clock::sleep,
                socketExists = { false },
            )

        assertFalse(appeared)
        assertEquals(10, clock.sleeps, "it must stop at the deadline rather than poll forever")
    }
}
