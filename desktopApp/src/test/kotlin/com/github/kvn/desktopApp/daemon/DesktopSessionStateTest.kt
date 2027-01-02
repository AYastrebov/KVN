package com.github.kvn.desktopApp.daemon

import com.github.kvn.desktopApp.awaitUntil
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.VpnState
import com.github.kvn.session.TunnelController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Real time one wait may take; only the controller's address lookup leaves the virtual clock. */
private const val REAL_WAIT_MS = 5000L

/** The state the user sees: [TunnelController] over [ShoesDaemonEngine] over [FakeShoesd]. */
@OptIn(ExperimentalCoroutinesApi::class)
class DesktopSessionStateTest {
    private val dispatcher = StandardTestDispatcher()
    private val daemon = FakeShoesd(dispatcher)
    private val paths = DesktopPaths(Path(SystemTemporaryDirectory, "kvn-state-${Random.nextInt()}")).ensureExists()

    @AfterTest
    fun cleanUp() = daemon.close()

    @Test
    fun aStopNobodyHereAskedForIsAnError() =
        test {
            val controller = connected()

            daemon.transition(stopped())
            runCurrent()

            controller.assertStoppedUnexpectedly()
        }

    @Test
    fun ourOwnStopIsNotAnError() =
        test {
            val controller = connected()

            controller.stop()
            runCurrent()

            assertEquals(VpnState.Disconnected, controller.state.value)
        }

    @Test
    fun theEndOfTheOldSessionDoesNotEndTheNewOne() =
        test {
            val controller = connected()

            controller.stop()
            controller.connect()
            await { daemon.starts == 2 }
            runCurrent()

            controller.assertConnected()
        }

    @Test
    fun aHelperThatAnswersInTimeKeepsTheSessionConnected() =
        test {
            val controller = connected()

            daemon.reach = Reach.REFUSES
            daemon.dropStream()
            advanceTimeBy(7.seconds)
            daemon.reach = Reach.ANSWERS
            advanceTimeBy(60.seconds)

            controller.assertConnected()
        }

    @Test
    fun aHelperThatAnswersInTimeWithoutTheSessionIsAnUnexpectedStop() =
        test {
            val controller = connected()

            daemon.die()
            advanceTimeBy(7.seconds)
            controller.assertConnected()
            daemon.reach = Reach.ANSWERS
            advanceTimeBy(1.seconds)

            controller.assertStoppedUnexpectedly()
        }

    @Test
    fun aHelperThatRefusesEveryCallIsLostTenSecondsAfterTheDrop() = losesContact(Reach.REFUSES) { connected() }

    @Test
    fun aHelperThatNeverAnswersACallIsLostTenSecondsAfterTheDrop() = losesContact(Reach.HANGS) { connected() }

    @Test
    fun aStopEndsTheWaitForTheHelper() =
        test {
            val controller = connected()

            daemon.dropStream()
            controller.stop()
            runCurrent()
            daemon.reach = Reach.REFUSES
            advanceTimeBy(60.seconds)

            assertEquals(VpnState.Disconnected, controller.state.value)
        }

    @Test
    fun aNewStartEndsTheWaitForTheHelper() =
        test {
            val controller = connected()
            daemon.reach = Reach.HANGS
            daemon.dropStream()
            advanceTimeBy(9.seconds)
            daemon.reach = Reach.ANSWERS
            controller.connect()
            await { daemon.starts == 2 }

            advanceTimeBy(20.seconds)

            controller.assertConnected()
        }

    @Test
    fun afterLostContactConnectReplacesTheSessionTheHelperStillRuns() = reconnectsAfterLosing(Reach.REFUSES) {}

    @Test
    fun afterAHelperThatNeverAnsweredConnectReplacesTheSession() = reconnectsAfterLosing(Reach.HANGS) {}

    @Test
    fun afterLostContactConnectWorksWhenTheOldSessionIsGone() = reconnectsAfterLosing(Reach.REFUSES) { daemon.die() }

    @Test
    fun connectGivesUpOnAHelperThatNeverConfirmsTheStop() =
        test {
            val controller = connected()
            daemon.reach = Reach.HANGS
            daemon.dropStream()
            advanceTimeBy(11.seconds)
            controller.assertLostContact()

            controller.connect()
            advanceTimeBy(30.seconds)
            assertEquals(VpnState.Connecting, controller.state.value)
            advanceTimeBy(1.seconds)
            assertIs<VpnState.Error>(controller.state.value)

            daemon.reach = Reach.ANSWERS
            controller.connect()
            await { controller.state.value is VpnState.Connected }
            assertEquals(2, daemon.starts)
        }

    @Test
    fun anUnreachableHelperIsNoErrorWithoutASession() =
        test {
            val controller = controller()

            daemon.die()
            advanceTimeBy(60.seconds)

            assertEquals(VpnState.Disconnected, controller.state.value)
        }

    @Test
    fun anAdoptedSessionIsAnErrorWhenSomebodyElseStopsIt() =
        test {
            val controller = adopted()

            daemon.transition(stopped())
            runCurrent()

            controller.assertStoppedUnexpectedly()
        }

    @Test
    fun anAdoptedSessionIsLostWithItsHelper() = losesContact(Reach.REFUSES) { adopted() }

    private fun losesContact(
        reach: Reach,
        session: TestScope.() -> TunnelController,
    ) = test {
        val controller = session()

        daemon.reach = reach
        daemon.dropStream()
        advanceTimeBy(10.seconds)
        controller.assertConnected()

        runCurrent()
        controller.assertLostContact()
    }

    private fun reconnectsAfterLosing(
        reach: Reach,
        meanwhile: () -> Unit,
    ) = test {
        val controller = connected()
        daemon.reach = reach
        daemon.dropStream()
        advanceTimeBy(11.seconds)
        controller.assertLostContact()

        meanwhile()
        daemon.reach = Reach.ANSWERS
        advanceTimeBy(60.seconds)
        controller.assertLostContact()

        controller.connect()
        await { controller.state.value is VpnState.Connected }
        assertEquals(2, daemon.starts)
        assertEquals(running(), daemon.status)
    }

    private fun test(body: suspend TestScope.() -> Unit) = runTest(dispatcher) { body() }

    private fun TestScope.controller(): TunnelController {
        val engine = ShoesDaemonEngine(DaemonClient(daemon.channel), backgroundScope, paths)
        return TunnelController(engine, {}, backgroundScope).also { runCurrent() }
    }

    private fun TunnelController.connect() = start(LITERAL_SERVER, DnsChoice.Preset(DnsProvider.Cloudflare))

    private fun TestScope.connected(): TunnelController =
        controller().also {
            it.connect()
            await { it.state.value is VpnState.Connected }
        }

    /** KVN restarted over a tunnel the daemon kept. */
    private fun TestScope.adopted(): TunnelController {
        daemon.transition(running())
        return controller().also { assertTrue(it.adopted.value) }
    }

    /** Blocks instead of suspending: a suspended test body lets `runTest` advance the clock on its own. */
    private fun TestScope.await(condition: () -> Boolean) {
        val held =
            awaitUntil(REAL_WAIT_MS, intervalMs = 1) {
                runCurrent()
                condition()
            }
        check(held) { "the condition did not hold within $REAL_WAIT_MS ms" }
    }

    private fun TunnelController.assertStoppedUnexpectedly() =
        assertEquals("The engine stopped unexpectedly", assertIs<VpnState.Error>(state.value).reason)

    private fun TunnelController.assertLostContact() =
        assertEquals(StartFailure.HELPER_LOST, assertIs<VpnState.Error>(state.value).startFailure)

    private fun TunnelController.assertConnected() = assertTrue(state.value is VpnState.Connected, "${state.value}")
}
