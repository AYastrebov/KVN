package com.github.kvn.session

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The controller's rules for what a host's service may do at a session's
 * end — [TunnelController.settleEngine] — and for whose death a
 * [EngineEvent.Died] is. Split from [TunnelControllerTest] for size; the
 * fakes and the waits are shared.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TunnelControllerSettleTest {
    private val engine = FakeEngine()
    private val log = RecordingLog()

    private fun controller(
        engine: TunnelEngine = this.engine,
        scope: CoroutineScope,
        log: SessionLog = this.log,
    ) = TunnelController(engine, log, scope)

    @Test
    fun aDeathBeforeTheCurrentStartReachedTheEngineIsAnOlderSessionsAndIsDropped() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            engine.emit(EngineEvent.Running())
            awaitCondition { c.state.value is VpnState.Connected }

            // A replacement start, held before it is handed to the engine, so
            // the death — the old session's, say a failed restart — lands
            // while the new request is Connecting and owns no session yet.
            val held = CompletableDeferred<Unit>()
            engine.capabilityGate = held
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            assertEquals(VpnState.Connecting, c.state.value)
            engine.emit(EngineEvent.Died("old session fell over"))
            runCurrent()
            assertEquals(VpnState.Connecting, c.state.value, "an older session's death is not the new request's error")
            assertTrue(log.lines.any { "older session" in it }, log.lines.toString())

            engine.capabilityGate = null
            held.complete(Unit)
            awaitCondition { engine.starts >= 2 }
            engine.emit(EngineEvent.Running())
            awaitCondition { c.state.value is VpnState.Connected }

            // Its own death, once handed over, is its error.
            engine.emit(EngineEvent.Died("new session fell over"))
            awaitCondition { c.state.value is VpnState.Error }
        }

    /**
     * The event may name the session that died. Consumed however late — here
     * after a replacement start has been handed over and is up — a death of
     * the plan before it is not the replacement's.
     */
    @Test
    fun aDeathNamingAnEarlierPlanIsDroppedHoweverLateItArrives() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            val first = assertNotNull(engine.lastPlan)
            engine.emit(EngineEvent.Running())
            awaitCondition { c.state.value is VpnState.Connected }

            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 2 }
            val second = assertNotNull(engine.lastPlan)
            assertTrue(first !== second)

            engine.emit(EngineEvent.Died("restart of the first session failed", of = first))
            runCurrent()
            assertEquals(VpnState.Connecting, c.state.value, "the first session's death is not the second's error")
            assertTrue(log.lines.any { "older session" in it }, log.lines.toString())

            engine.emit(EngineEvent.Died("the second session fell over", of = second))
            awaitCondition { c.state.value is VpnState.Error }
        }

    /** The mirror of the death rule: a superseded start's session coming up is not the replacement's tunnel. */
    @Test
    fun aRunningNamingAnEarlierPlanDoesNotConnectTheReplacement() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            val first = assertNotNull(engine.lastPlan)

            // The replacement is handed over (held before the engine lock
            // would be, in a real engine) when the first start's tunnel
            // reports up.
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 2 }
            val second = assertNotNull(engine.lastPlan)
            engine.emit(EngineEvent.Running(of = first))
            runCurrent()
            assertEquals(VpnState.Connecting, c.state.value, "the first session's Running is not the second's")
            assertTrue(log.lines.any { "ignored" in it }, log.lines.toString())

            engine.emit(EngineEvent.Running(of = second))
            awaitCondition { c.state.value is VpnState.Connected }
        }

    /** Before the replacement is handed over, no Running — named or not — can be its tunnel coming up. */
    @Test
    fun aRunningBeforeTheReplacementIsHandedOverDoesNotConnectIt() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            val first = assertNotNull(engine.lastPlan)

            // The replacement is Connecting and held before its hand-over
            // when the first start's tunnel reports up — named, and unnamed.
            val held = CompletableDeferred<Unit>()
            engine.capabilityGate = held
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            assertEquals(VpnState.Connecting, c.state.value)
            engine.emit(EngineEvent.Running(of = first))
            engine.emit(EngineEvent.Running())
            runCurrent()
            assertEquals(VpnState.Connecting, c.state.value, "a tunnel the replacement did not start is not its own")
            assertEquals(2, log.lines.count { "ignored" in it }, log.lines.toString())

            engine.capabilityGate = null
            held.complete(Unit)
            awaitCondition { engine.starts >= 2 }
            engine.emit(EngineEvent.Running(of = assertNotNull(engine.lastPlan)))
            awaitCondition { c.state.value is VpnState.Connected }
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

    @Test
    fun settleEngineStopsAnEngineLeftUpByAStartThatFailedInPreparation() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            engine.emit(EngineEvent.Running())
            awaitCondition { c.state.value is VpnState.Connected }

            // A second start over the live session that fails before the lock:
            // Error, and the controller has not touched the engine.
            c.start("not a share link", DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { c.state.value is VpnState.Error }
            assertEquals(0, engine.stops)

            assertEquals(TunnelController.Settlement.DOWN, c.settleEngine())
            assertEquals(1, engine.stops, "the session the failed start left behind must come down")
            assertIs<VpnState.Error>(c.state.value, "settling does not disturb the terminal state")
        }

    @Test
    fun settleEngineLeavesTheEngineToANewerStart() =
        runTest {
            val c = controller(scope = backgroundScope)
            assertEquals(TunnelController.Settlement.DOWN, c.settleEngine(), "idle: nothing to do, the state terminal")
            assertEquals(1, engine.stops, "the idempotent stop is still asked for")

            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            assertEquals(TunnelController.Settlement.MOVED_ON, c.settleEngine(), "a start in flight owns the engine")
            assertEquals(1, engine.stops)
            awaitCondition { engine.starts >= 1 }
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

    /**
     * Over an Error already showing, a stop that cannot be confirmed keeps
     * that Error — it is the one that tells the user what to do.
     */
    @Test
    fun settleEngineKeepsAnExistingErrorOverTheGenericOne() =
        runTest {
            val c = controller(engine = ThrowingStopEngine(), scope = backgroundScope)
            c.start("not a share link", DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { c.state.value is VpnState.Error }
            val reason = assertIs<VpnState.Error>(c.state.value).reason

            assertEquals(TunnelController.Settlement.UNCONFIRMED, c.settleEngine())

            assertEquals(reason, assertIs<VpnState.Error>(c.state.value).reason)
            assertTrue(log.lines.any { "engine failed to stop" in it }, log.lines.toString())
        }

    /**
     * A settle-stop that fails while a start has queued behind it: the
     * generation advances so that start does not run against an engine of
     * unknown state, and the Error that was showing stays.
     */
    @Test
    fun aStartQueuedBehindAFailedSettleStopDoesNotRun() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val gated = GatedThrowingStopEngine(gate)
            val c = controller(engine = gated, scope = backgroundScope)
            c.start("not a share link", DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { c.state.value is VpnState.Error }
            val reason = assertIs<VpnState.Error>(c.state.value).reason

            val settling = backgroundScope.async { c.settleEngine() }
            runCurrent()
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            assertEquals(VpnState.Connecting, c.state.value)
            gate.complete(Unit)
            awaitCondition { settling.isCompleted }

            assertEquals(TunnelController.Settlement.UNCONFIRMED, settling.await())
            awaitCondition { c.state.value is VpnState.Error }
            runCurrent()
            assertEquals(0, gated.starts, "the queued start must see itself superseded")
            val after = assertIs<VpnState.Error>(c.state.value).reason
            assertTrue("may still be running" in after || after == reason, after)
        }

    @Test
    fun settleEngineReportsAStopItCouldNotConfirm() =
        runTest {
            val c = controller(engine = ThrowingStopEngine(), scope = backgroundScope)
            assertEquals(TunnelController.Settlement.UNCONFIRMED, c.settleEngine())

            val state = assertIs<VpnState.Error>(c.state.value)
            assertTrue("may still be running" in state.reason, state.reason)
            assertTrue(log.lines.any { "engine failed to stop" in it }, log.lines.toString())
        }
}
