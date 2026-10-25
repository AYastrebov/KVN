package com.github.kvn.session

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The controller as the one authority over the engine: a start over a live
 * session stops it first, a network handover is a restart it performs
 * itself, and whose death a death is. Split from [TunnelControllerTest] for
 * size; the fakes and the waits are shared.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TunnelControllerLifecycleTest {
    private val engine = FakeEngine()
    private val log = RecordingLog()

    private fun controller(
        engine: TunnelEngine = this.engine,
        scope: CoroutineScope,
        log: SessionLog = this.log,
    ) = TunnelController(engine, log, scope)

    private suspend fun TestScope.connected(c: TunnelController) {
        c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
        awaitCondition { engine.starts >= 1 }
        engine.emit(EngineEvent.Running)
        awaitCondition { c.state.value is VpnState.Connected }
    }

    @Test
    fun aStartOverALiveSessionStopsItFirst() =
        runTest {
            val c = controller(scope = backgroundScope)
            connected(c)

            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 2 }

            assertEquals(listOf("start", "stop", "start"), engine.calls)
            assertEquals(VpnState.Connecting, c.state.value)
            engine.emit(EngineEvent.Running)
            awaitCondition { c.state.value is VpnState.Connected }
        }

    /** A start whose preparation fails over a live session leaves no tunnel behind its Error. */
    @Test
    fun aFailedStartOverALiveSessionLeavesTheEngineDown() =
        runTest {
            val c = controller(scope = backgroundScope)
            connected(c)

            c.start("not a share link", DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { c.state.value is VpnState.Error }

            assertEquals(1, engine.stops, "the live session came down before the link was even parsed")
            assertEquals(1, engine.starts)
        }

    @Test
    fun aNetworkChangeRebuildsTheSessionFromTheSameRequest() =
        runTest {
            val c = controller(scope = backgroundScope)
            connected(c)
            val plan = assertNotNull(engine.lastPlan)

            engine.emit(EngineEvent.NetworkChanged)
            awaitCondition { engine.starts >= 2 }

            assertEquals(listOf("start", "stop", "start"), engine.calls)
            val rebuilt = assertNotNull(engine.lastPlan)
            assertTrue(plan !== rebuilt, "prepared again on the new network, not reused")
            assertEquals(plan.config, rebuilt.config)
            assertEquals(VpnState.Connecting, c.state.value, "the UI sees the rebuild")
            assertTrue(log.lines.any { "network changed" in it }, log.lines.toString())
            engine.emit(EngineEvent.Running)
            awaitCondition { c.state.value is VpnState.Connected }
        }

    /** An adopted session is a tunnel too: a replacement start takes it down first, even one that fails to parse. */
    @Test
    fun aFailedStartOverAnAdoptedSessionStopsItFirst() =
        runTest {
            engine.current = EngineState(running = true, uploadBytes = 1, downloadBytes = 2)
            val c = controller(scope = backgroundScope)
            awaitCondition { c.state.value is VpnState.Connected }

            c.start("not a share link", DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { c.state.value is VpnState.Error }

            assertEquals(1, engine.stops, "the adopted tunnel came down before the link was parsed")
            assertEquals(0, engine.starts)
        }

    /** A session this controller only adopted has no request to rebuild from; it is left running. */
    @Test
    fun aNetworkChangeOverAnAdoptedSessionLeavesItAlone() =
        runTest {
            engine.current = EngineState(running = true, uploadBytes = 5, downloadBytes = 6)
            val c = controller(scope = backgroundScope)
            awaitCondition { c.state.value is VpnState.Connected }

            engine.emit(EngineEvent.NetworkChanged)
            awaitCondition { log.lines.any { "left as it is" in it } }
            runCurrent()

            assertIs<VpnState.Connected>(c.state.value, "not stuck at Connecting")
            assertEquals(0, engine.stops)
            assertEquals(0, engine.starts)
        }

    /** The engine reporting the session gone ends it: the next start has nothing to bring down first. */
    @Test
    fun aDeathEndsTheSessionTheNextStartWouldOtherwiseStop() =
        runTest {
            val c = controller(scope = backgroundScope)
            connected(c)

            engine.emit(EngineEvent.Died("gone"))
            awaitCondition { c.state.value is VpnState.Error }
            runCurrent()

            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 2 }
            assertEquals(0, engine.stops, "nothing was live to stop")
        }

    @Test
    fun aNetworkChangeWhenNotConnectedChangesNothing() =
        runTest {
            val c = controller(scope = backgroundScope)
            engine.emit(EngineEvent.NetworkChanged)
            runCurrent()
            assertEquals(VpnState.Disconnected, c.state.value)
            assertEquals(0, engine.stops)

            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            engine.emit(EngineEvent.NetworkChanged)
            runCurrent()
            assertEquals(VpnState.Connecting, c.state.value)
            assertEquals(0, engine.stops, "a session still connecting is not rebuilt")
        }

    /** A stop the user issues while a rebuild is in flight supersedes it: the engine ends down. */
    @Test
    fun aStopDuringARebuildWins() =
        runTest {
            val c = controller(scope = backgroundScope)
            connected(c)
            val held = CompletableDeferred<Unit>()
            engine.startGate = held
            engine.emit(EngineEvent.NetworkChanged)
            awaitCondition { engine.starts >= 2 }
            assertEquals(VpnState.Connecting, c.state.value)

            c.stop()
            assertEquals(VpnState.Disconnecting, c.state.value)
            engine.startGate = null
            held.complete(Unit)
            awaitCondition { c.state.value == VpnState.Disconnected }

            assertEquals(2, engine.stops, "the rebuilt session came down too")
        }

    /** A stop that lands while the rebuild's own stop is in flight supersedes it: the old plan is not started again. */
    @Test
    fun aStopDuringTheRebuildsTeardownKeepsTheOldPlanDown() =
        runTest {
            val c = controller(scope = backgroundScope)
            connected(c)
            val held = CompletableDeferred<Unit>()
            engine.stopGate = held
            engine.emit(EngineEvent.NetworkChanged)
            awaitCondition { c.state.value == VpnState.Connecting }
            runCurrent()

            c.stop()
            assertEquals(VpnState.Disconnecting, c.state.value)
            engine.stopGate = null
            held.complete(Unit)
            awaitCondition { c.state.value == VpnState.Disconnected }
            // The rebuild's own coroutine is still preparing on another
            // thread; it reports finding itself superseded once it is back.
            awaitCondition { log.lines.any { "superseded" in it } }

            assertEquals(1, engine.starts, "the rebuild found itself superseded after its teardown and started nothing")
        }

    /**
     * An engine's start can block past the next request. The events it then
     * emits — Running when it returns, a death of its session — are its
     * caller's, not the request now Connecting and waiting for the lock.
     */
    @Test
    fun eventsBeforeTheCurrentRequestIsHandedOverBelongToThePreviousStart() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }

            // The replacement, held before its hand-over, when the first
            // start's tunnel reports up and then falls over.
            val held = CompletableDeferred<Unit>()
            engine.capabilityGate = held
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            assertEquals(VpnState.Connecting, c.state.value)
            engine.emit(EngineEvent.Running)
            engine.emit(EngineEvent.Died("the first one fell over"))
            runCurrent()
            assertEquals(VpnState.Connecting, c.state.value, "neither event is the replacement's")

            engine.capabilityGate = null
            held.complete(Unit)
            awaitCondition { engine.starts >= 2 }
            engine.emit(EngineEvent.Running)
            awaitCondition { c.state.value is VpnState.Connected }
        }

    /** A rebuild whose start fails is the session's error, named for what it was. */
    @Test
    fun aRebuildThatFailsToStartIsAnError() =
        runTest {
            val c = controller(scope = backgroundScope)
            connected(c)
            engine.startFailure = IllegalStateException("no route")

            engine.emit(EngineEvent.NetworkChanged)
            awaitCondition { c.state.value is VpnState.Error }

            val reason = assertIs<VpnState.Error>(c.state.value).reason
            assertTrue("network change" in reason && "no route" in reason, reason)
        }

    /** Error is sticky: the daemon reporting a session gone after its start already threw changes nothing. */
    @Test
    fun aDeathDoesNotOverwriteAStickyError() =
        runTest {
            val throwing = ThrowingStartEngine()
            val c = controller(engine = throwing, scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { c.state.value is VpnState.Error }
            val reason = assertIs<VpnState.Error>(c.state.value).reason
            assertTrue("boom" in reason, reason)

            throwing.emit(EngineEvent.Died(null))
            runCurrent()

            assertEquals(reason, assertIs<VpnState.Error>(c.state.value).reason)
        }

    /** An engine may report a death between accepting a start and Running; it is this session's. */
    @Test
    fun aDeathWhileConnectingIsTheCurrentSessionsError() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            assertEquals(VpnState.Connecting, c.state.value)

            engine.emit(EngineEvent.Died("refused by the peer"))
            awaitCondition { c.state.value is VpnState.Error }

            assertEquals("refused by the peer", assertIs<VpnState.Error>(c.state.value).reason)
        }
}
