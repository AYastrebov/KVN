package com.github.kvn.desktopApp

import com.github.kvn.desktopApp.daemon.ShoesDaemonEngine
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.SimulatedEngine
import com.github.kvn.desktopApp.vpn.UnavailableEngine
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.StartFailureException
import com.github.kvn.session.TunnelEngine
import com.github.kvn.session.TunnelPlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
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
    fun aTransportThatCannotOpenRefusesToConnectInsteadOfKillingTheApp() {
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

        val failure = startFailureOf(engine)
        assertTrue("no native transport" in failure.message.orEmpty(), failure.message.orEmpty())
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
    fun linuxWithoutADaemonRefusesToConnect() {
        // The app must open, but a Connect that only looks like one is the
        // worst thing a VPN can show.
        assertNoHelper(selectEngine("Linux", socketExists = false, scope = scope, paths = paths))
    }

    @Test
    fun macOsWithoutADaemonRefusesToConnect() {
        assertNoHelper(selectEngine("Mac OS X", socketExists = false, scope = scope, paths = paths))
    }

    @Test
    fun windowsWithADaemonGetsTheRealEngine() {
        // Same protocol, same kind of socket: AF_UNIX, opened through the JDK
        // rather than a native Netty transport.
        assertIs<ShoesDaemonEngine>(selectEngine("Windows 11", socketExists = true, scope = scope, paths = paths))
    }

    @Test
    fun windowsWithoutADaemonRefusesToConnect() {
        assertNoHelper(selectEngine("Windows 11", socketExists = false, scope = scope, paths = paths))
    }

    @Test
    fun anOsWithNoDaemonRefusesToConnectEvenWithASocket() {
        // No shoesd exists for it, so whatever is listening at that path is
        // not ours to send a config to.
        val failure = startFailureOf(selectEngine("FreeBSD", socketExists = true, scope = scope, paths = paths))
        assertTrue("FreeBSD" in failure.message.orEmpty(), failure.message.orEmpty())
    }

    @Test
    fun theSimulationRunsOnlyWhenAskedFor() {
        for (socketExists in listOf(true, false)) {
            assertIs<SimulatedEngine>(
                selectEngine("Linux", socketExists = socketExists, scope = scope, paths = paths, simulate = true),
            )
        }
        assertTrue(simulationRequested { "true" })
        assertFalse(simulationRequested { null })
        assertFalse(simulationRequested { "" })
        assertFalse(simulationRequested { "0" })
    }

    private fun assertNoHelper(engine: TunnelEngine) {
        assertEquals(StartFailure.NO_HELPER, assertIs<StartFailureException>(startFailureOf(engine)).failure)
    }

    /** What a Connect on [engine] fails with; also that a stop after it is harmless. */
    private fun startFailureOf(engine: TunnelEngine): Throwable {
        val unavailable = assertIs<UnavailableEngine>(engine)
        return runBlocking {
            val failure = assertFails { unavailable.start(PLAN) }
            unavailable.stop()
            failure
        }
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

    private companion object {
        val PLAN =
            TunnelPlan.of(
                TunnelPlan.parse(
                    "vless://00000000-0000-4000-8000-000000000000@vpn.example.com:443" +
                        "?encryption=none&security=tls&sni=vpn.example.com&type=tcp#Example",
                ),
                DnsChoice.Default,
                platformCarriesIpv6 = false,
            )
    }
}
