package com.github.kvn.session

import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.advertisedIps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Named `localhost` so no test needs the network: the controller resolves the proxy before it generates. */
private const val VLESS = "vless://00000000-0000-0000-0000-000000000000@localhost:443?security=tls&sni=example.com"

/** A WireGuard peer with an IPv4 interface address only: it cannot deliver a v6 packet whatever the platform offers. */
private val WIREGUARD_V4_ONLY =
    """
    [Interface]
    PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
    Address = 10.0.0.2/32

    [Peer]
    PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
    Endpoint = 127.0.0.1:51820
    AllowedIPs = 0.0.0.0/0, ::/0
    """.trimIndent()

/** Real wall-clock budget for [TunnelControllerTest.awaitCondition]. */
private const val REAL_WAIT_TIMEOUT_MS = 5000L
private const val POLL_MS = 2L

/** How long a settled state is watched for a late write in the contention test. */
private const val SETTLE_MS = 20L

/** Rounds for the contention test; each is a fresh controller on a real multi-threaded dispatcher. */
private const val CONTENTION_ROUNDS = 150

/** Rounds for the reentrant stop-then-start test, for the same reason. */
private const val REENTRANT_ROUNDS = 40

/**
 * A dispatcher genuinely backed by a real thread — see
 * [TunnelControllerTest.awaitCondition]'s KDoc for why this is needed at
 * all. `InjectDispatcher` is a production-code rule; this is test-only code
 * whose whole purpose is naming a real dispatcher to escape `runTest`'s
 * virtual one.
 */
@Suppress("InjectDispatcher")
private val realWaitDispatcher = Dispatchers.Default.limitedParallelism(1)

/**
 * JVM-only on purpose: the controller resolves `localhost` through the
 * platform lookup, which iOS's actual does not implement. The state machine
 * it exercises is common.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TunnelControllerTest {
    private val engine = FakeEngine()
    private val log = RecordingLog()

    private fun controller(
        engine: TunnelEngine = this.engine,
        scope: CoroutineScope,
        log: SessionLog = this.log,
    ) = TunnelController(engine, log, scope)

    /**
     * Waits for [condition] to hold, escaping `runTest`'s virtual dispatcher
     * to do it.
     *
     * `TunnelController.start` resolves the proxy host — a real
     * `InetAddress.getAllByName` lookup on an IO dispatcher — before it ever
     * reaches `engine.start()`. That is a genuine hop onto a real thread, and
     * its completion resumes back onto the *test*'s virtual dispatcher, so no
     * number of `runCurrent()` calls on their own can be trusted to observe
     * it. Any assertion that depends on `engine.start()` having run needs
     * this instead of a bare `runCurrent()`. Bounded: either [condition]
     * becomes true promptly or the real timeout fails the test loudly.
     */
    @Suppress("RedundantSuspendModifier")
    private suspend fun TestScope.awaitCondition(condition: () -> Boolean) {
        if (condition()) return
        withContext(realWaitDispatcher) {
            withTimeout(REAL_WAIT_TIMEOUT_MS) {
                while (!condition()) {
                    runCurrent()
                    yield()
                }
            }
        }
    }

    @Test
    fun aCustomIpv6ResolverIsRefusedBeforeTheEngineSeesIt() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "2606:4700:4700::1111"))
            awaitCondition { c.state.value is VpnState.Error }

            val state = assertIs<VpnState.Error>(c.state.value)
            assertTrue("IPv6" in state.reason, state.reason)
            assertTrue("2606:4700:4700::1111" in state.reason, state.reason)
            assertNotNull(state.refusal)
            assertEquals(0, engine.starts, "the engine must never see the request")
        }

    @Test
    fun carriesIpv6WhenTheEngineSaysItCan() =
        runTest {
            engine.capabilities = setOf(CAPABILITY_IPV6)
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }

            val yaml = assertNotNull(engine.lastPlan).yaml()
            assertTrue("\"::/1\"" in yaml && "\"8000::/1\"" in yaml, yaml)
            assertFalse("::/0" in yaml, "carrying v6 writes no catch-all: $yaml")
            assertTrue(log.lines.any { "ipv6: carried" in it }, log.lines.toString())
        }

    @Test
    fun dropsIpv6WhenTheEngineDoesNotSayIt() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }

            val yaml = assertNotNull(engine.lastPlan).yaml()
            assertTrue("- masks: \"::/0\"" in yaml, yaml)
            assertFalse("\"::/1\"" in yaml, yaml)
            assertTrue(log.lines.any { "ipv6: dropped" in it }, log.lines.toString())
        }

    @Test
    fun anIpv4OnlyWireGuardPeerKeepsTheResolverRefusalAndDropsIpv6() =
        runTest {
            engine.capabilities = setOf(CAPABILITY_IPV6)
            val c = controller(scope = backgroundScope)
            c.start(WIREGUARD_V4_ONLY, DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "2606:4700:4700::1111"))
            awaitCondition { c.state.value is VpnState.Error }
            val state = assertIs<VpnState.Error>(c.state.value)
            assertTrue("no IPv6 address" in state.reason, state.reason)
            assertEquals(0, engine.starts, "the engine must never see the request")

            c.start(WIREGUARD_V4_ONLY, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            val yaml = assertNotNull(engine.lastPlan).yaml()
            assertTrue("- masks: \"::/0\"" in yaml, yaml)
            assertFalse("\"::/1\"" in yaml, yaml)
            assertTrue(log.lines.any { "dropped: the peer has no IPv6 side" in it }, log.lines.toString())
        }

    @Test
    fun aCustomIpv6ResolverGoesThroughWhenIpv6IsCarried() =
        runTest {
            engine.capabilities = setOf(CAPABILITY_IPV6)
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "2606:4700:4700::1111"))
            awaitCondition { engine.starts >= 1 }

            assertEquals(listOf("2606:4700:4700::1111"), engine.lastPlan?.dnsServers)
        }

    /** An engine that resolves the proxy itself (the iOS extension) is handed the host as named. */
    @Test
    fun anEngineThatResolvesForItselfGetsTheHostAsNamed() =
        runTest {
            engine.resolvesProxy = false
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }

            val plan = assertNotNull(engine.lastPlan)
            assertEquals("localhost", plan.excludeAddress)
            assertTrue("address: \"localhost:443\"" in plan.yaml())
        }

    /**
     * A start that resumes late from `capabilities()` must not reach the
     * engine: the newer one is what passes the generation check, and the
     * engine must start with its plan, not the old request's.
     */
    @Test
    fun aSupersededStartNeverReachesTheEngine() =
        runTest {
            val c = controller(scope = backgroundScope)
            val slowAnswer = CompletableDeferred<Unit>()
            engine.capabilityGate = slowAnswer
            c.start(
                "vless://00000000-0000-0000-0000-000000000000@localhost:443?security=tls&sni=old.example",
                DnsChoice.Preset(DnsProvider.Cloudflare),
            )
            runCurrent()
            engine.capabilityGate = null
            c.start(
                "vless://00000000-0000-0000-0000-000000000000@127.0.0.1:8443?security=tls&sni=new.example",
                DnsChoice.Preset(DnsProvider.Quad9),
            )
            awaitCondition { engine.starts >= 1 }
            assertEquals("127.0.0.1", engine.lastPlan?.excludeAddress)

            slowAnswer.complete(Unit)
            runCurrent()
            assertEquals(1, engine.starts, "the superseded start must not reach the engine")
            val yaml = assertNotNull(engine.lastPlan).yaml()
            assertTrue("127.0.0.1:8443" in yaml && "old.example" !in yaml, yaml)
            assertEquals(VpnState.Connecting, c.state.value)
        }

    /**
     * A start that resumes late and then fails — an unparseable link, a
     * refused resolver — must not publish Error over a stop() or a newer
     * start() that took over meanwhile: Error is sticky, and the newer
     * session's Running would then be ignored.
     */
    @Test
    fun aSupersededStartsFailureDoesNotReplaceTheCurrentState() =
        runTest {
            val c = controller(scope = backgroundScope)
            val slowAnswer = CompletableDeferred<Unit>()
            engine.capabilityGate = slowAnswer
            c.start("not a share link", DnsChoice.Preset(DnsProvider.Cloudflare))
            runCurrent()
            c.stop()
            runCurrent()
            assertEquals(VpnState.Disconnected, c.state.value)

            slowAnswer.complete(Unit)
            runCurrent()
            assertEquals(VpnState.Disconnected, c.state.value, "a stale failure must not land")

            val slowRefusal = CompletableDeferred<Unit>()
            engine.capabilityGate = slowRefusal
            c.start(VLESS, DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "2606:4700:4700::1111"))
            runCurrent()
            engine.capabilityGate = null
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            slowRefusal.complete(Unit)
            runCurrent()
            assertEquals(VpnState.Connecting, c.state.value)
            engine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), c.state.value)
        }

    /**
     * The interleaving the request lock closes: a stale request checks its
     * generation, a newer request publishes its state and bumps, and the
     * stale request then writes Error on top. It cannot be forced from a
     * test, so this drives it under real contention — a held capability
     * answer released on one thread in the same instant a stop() or a newer
     * start() is issued on another, many rounds — and holds the invariant
     * the lock guarantees: the newer request's state is what remains.
     */
    @Test
    fun aStaleFailureNeverLandsOverANewerRequestUnderContention() {
        repeat(CONTENTION_ROUNDS) { round ->
            val racer = FakeEngine()

            // Real threads on purpose: the race is between them.
            @Suppress("InjectDispatcher")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val c = controller(engine = racer, scope = scope, log = RecordingLog())
            val held = CompletableDeferred<Unit>()
            racer.capabilityGate = held
            c.start("not a share link", DnsChoice.Preset(DnsProvider.Cloudflare))
            racer.capabilityGate = null
            val supersedeWithStop = round % 2 == 0
            val together = CyclicBarrier(2)
            val releaser =
                thread {
                    together.await()
                    held.complete(Unit)
                }
            together.await()
            if (supersedeWithStop) {
                c.stop()
            } else {
                c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            }
            releaser.join()
            val expected = if (supersedeWithStop) VpnState.Disconnected else VpnState.Connecting
            assertTrue(
                awaitReal { c.state.value == expected && (supersedeWithStop || racer.starts == 1) },
                "round $round: ${c.state.value} (expected $expected, starts ${racer.starts})",
            )
            // The state must stay put once the stale request's failure has been dropped.
            Thread.sleep(SETTLE_MS)
            assertEquals(expected, c.state.value, "round $round")
            scope.cancel()
        }
    }

    /**
     * A `state` collector can be resumed on the publishing thread, inside
     * the publication itself — `Dispatchers.Unconfined` here, and in the UI
     * `Main.immediate`, which Compose uses — and may react by calling back
     * into the controller. The publication must therefore hold no lock the
     * callback would need: a spin lock there spun forever on its own thread,
     * and `start()` never returned. The thread is a daemon so that failure
     * cannot also hang the test JVM.
     */
    @Test
    fun aCollectorResumedInsideAPublicationMayCallBackWithoutDeadlock() {
        @Suppress("InjectDispatcher")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val c = controller(scope = scope)
        val seen = CopyOnWriteArrayList<VpnState>()
        @Suppress("InjectDispatcher")
        scope.launch(Dispatchers.Unconfined) {
            c.state.collect { state ->
                seen += state
                if (state == VpnState.Connecting) c.stop()
            }
        }
        val starter = thread(isDaemon = true) { c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare)) }
        starter.join(REAL_WAIT_TIMEOUT_MS)
        assertFalse(starter.isAlive, "start() never returned: the publication deadlocked on its own collector")
        assertTrue(awaitReal { c.state.value == VpnState.Disconnected }, "settled at ${c.state.value}")
        assertEquals(VpnState.Disconnected, seen.first())
        assertTrue(VpnState.Connecting in seen, seen.toString())
        assertEquals(0, engine.starts, "the stop issued from inside the Connecting publication superseded the start")
        scope.cancel()
    }

    /**
     * The reverse of the case above: a collector that answers Disconnecting
     * with `start()`. Made from inside the stop's publication, the newer
     * start's coroutine is launched *before* the older stop's, so the engine
     * can be started by the new request and then stopped by the old one —
     * which cannot publish Disconnected either, its generation being stale,
     * leaving Connecting over a stopped tunnel. Whichever coroutine wins the
     * lock, the engine's last operation must be the newer start's. Repeated,
     * because which one wins is a race between two real threads; the
     * simulation-like engine (`resolvesProxy = false`) keeps the start from
     * suspending so that the hazardous order is the common one.
     */
    @Test
    fun aStartIssuedFromInsideTheStopPublicationIsNotUndoneByThatStop() {
        repeat(REENTRANT_ROUNDS) { round ->
            val fake = FakeEngine().apply { resolvesProxy = false }

            @Suppress("InjectDispatcher")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val c = controller(engine = fake, scope = scope, log = RecordingLog())
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            assertTrue(awaitReal { fake.starts == 1 }, "round $round: first start never reached the engine")

            @Suppress("InjectDispatcher")
            scope.launch(Dispatchers.Unconfined) {
                c.state.collect { state ->
                    if (state == VpnState.Disconnecting) c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
                }
            }
            c.stop()

            assertTrue(
                awaitReal { fake.starts == 2 && c.state.value == VpnState.Connecting },
                "round $round: ${c.state.value}",
            )
            Thread.sleep(SETTLE_MS)
            assertEquals(VpnState.Connecting, c.state.value, "round $round")
            assertEquals("start", fake.calls.last(), "round $round: the newer start must be the last engine call")
            scope.cancel()
        }
    }

    /**
     * The same reentrant order, but the engine rejects the second start — a
     * real engine may, with the first tunnel still up. A rejected start owns
     * nothing, so the pending stop must still take the engine down; had the
     * failed attempt claimed ownership, the stop would skip and the first
     * tunnel stay up under an Error.
     */
    @Test
    fun aRejectedStartDoesNotKeepThePendingStopFromStoppingTheEngine() {
        repeat(REENTRANT_ROUNDS) { round ->
            val fake = FakeEngine().apply { resolvesProxy = false }

            @Suppress("InjectDispatcher")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val c = controller(engine = fake, scope = scope, log = RecordingLog())
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            assertTrue(awaitReal { fake.starts == 1 }, "round $round: first start never reached the engine")
            fake.startFailure = IllegalStateException("a session is already running")

            @Suppress("InjectDispatcher")
            scope.launch(Dispatchers.Unconfined) {
                c.state.collect { state ->
                    if (state == VpnState.Disconnecting) c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
                }
            }
            c.stop()

            assertTrue(
                awaitReal { fake.starts == 2 && fake.stops == 1 },
                "round $round: ${fake.calls}, ${c.state.value}",
            )
            Thread.sleep(SETTLE_MS)
            assertEquals(1, fake.stops, "round $round: the stop must take the engine down once")
            assertIs<VpnState.Error>(c.state.value, "round $round")
            scope.cancel()
        }
    }

    @Test
    fun aDeathBeforeTheCurrentStartReachedTheEngineIsAnOlderSessionsAndIsDropped() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            engine.emit(EngineEvent.Running)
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
            engine.emit(EngineEvent.Running)
            awaitCondition { c.state.value is VpnState.Connected }

            // Its own death, once handed over, is its error.
            engine.emit(EngineEvent.Died("new session fell over"))
            awaitCondition { c.state.value is VpnState.Error }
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
            engine.emit(EngineEvent.Running)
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

    @Test
    fun settleEngineReportsAStopItCouldNotConfirm() =
        runTest {
            val c = controller(engine = ThrowingStopEngine(), scope = backgroundScope)
            assertEquals(TunnelController.Settlement.UNCONFIRMED, c.settleEngine())

            val state = assertIs<VpnState.Error>(c.state.value)
            assertTrue("may still be running" in state.reason, state.reason)
            assertTrue(log.lines.any { "engine failed to stop" in it }, log.lines.toString())
        }

    private fun awaitReal(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REAL_WAIT_TIMEOUT_MS)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
        return condition()
    }

    @Test
    fun startHandsTheEngineThePlanAndReachesConnectedOnRunning() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            runCurrent()
            assertEquals(VpnState.Connecting, c.state.value)
            awaitCondition { engine.starts >= 1 }
            assertEquals(1, engine.starts)
            val plan = assertNotNull(engine.lastPlan)
            val yaml = plan.yaml()
            assertTrue(yaml.startsWith("- device_fd: 0"), yaml)
            // The engine dials the literal the platform excludes; the name stays as SNI.
            assertTrue("address: \"${plan.excludeAddress}:443\"" in yaml, yaml)
            assertTrue("sni_hostname: \"example.com\"" in yaml, yaml)
            engine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), c.state.value)
        }

    @Test
    fun sendsAResolvedLiteralRatherThanTheHostname() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.lastPlan != null }

            val plan = assertNotNull(engine.lastPlan)
            assertNotEquals("localhost", plan.excludeAddress, "the engine needs a literal, not a name")
            assertFalse(':' in plan.excludeAddress, "IPv4 is preferred: ${plan.excludeAddress}")
            val yaml = plan.yaml()
            assertFalse("localhost:443" in yaml, "a hostname in the config makes the engine resolve it itself")
        }

    /** The AmneziaWG peer case that found this: an `Endpoint` by name. */
    @Test
    fun aWireGuardEndpointByNameIsHandedToTheEngineAsTheExcludedLiteral() =
        runTest {
            val c = controller(scope = backgroundScope)
            val byName = WIREGUARD_V4_ONLY.replace("127.0.0.1:51820", "localhost:51820")
            c.start(byName, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.lastPlan != null }
            val plan = assertNotNull(engine.lastPlan)
            assertTrue("address: \"${plan.excludeAddress}:51820\"" in plan.yaml())
            assertFalse("localhost" in plan.yaml())
            assertTrue(
                log.lines.any { "start requested for localhost (${plan.excludeAddress}):51820" in it },
                log.lines.toString(),
            )
        }

    @Test
    fun sendsTheChosenResolvers() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Quad9))
            awaitCondition { engine.lastPlan != null }
            assertEquals(DnsChoice.Preset(DnsProvider.Quad9).advertisedIps(), engine.lastPlan?.dnsServers)
        }

    @Test
    fun trafficUpdatesTheCounters() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS)
            engine.emit(EngineEvent.Running)
            engine.emit(EngineEvent.Traffic(uploadBytes = 10, downloadBytes = 20))
            runCurrent()
            assertEquals(VpnState.Connected(uploadBytes = 10, downloadBytes = 20), c.state.value)
        }

    @Test
    fun deathWhileConnectedBecomesError() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS)
            engine.emit(EngineEvent.Running)
            engine.emit(EngineEvent.Died("handshake timeout"))
            runCurrent()
            assertEquals("handshake timeout", assertIs<VpnState.Error>(c.state.value).reason)
        }

    @Test
    fun deathAfterStopStaysDisconnected() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS)
            engine.emit(EngineEvent.Running)
            runCurrent()
            c.stop()
            runCurrent()
            assertEquals(VpnState.Disconnected, c.state.value)
            assertEquals(1, engine.stops)
            engine.emit(EngineEvent.Died(null))
            runCurrent()
            assertEquals(VpnState.Disconnected, c.state.value)
        }

    @Test
    fun engineStartFailureBecomesError() =
        runTest {
            val c = controller(engine = ThrowingStartEngine(), scope = backgroundScope)
            c.start(VLESS)
            runCurrent()
            awaitCondition { c.state.value !is VpnState.Connecting }
            val state = assertIs<VpnState.Error>(c.state.value)
            assertTrue("boom" in state.reason, state.reason)
        }

    @Test
    fun malformedLinkIsAnErrorWithoutTouchingTheEngine() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start("not a link")
            runCurrent()
            assertIs<VpnState.Error>(c.state.value)
            assertEquals(0, engine.starts)
        }

    @Test
    fun transitionsAreLogged() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS)
            // The "start requested" line follows the off-thread resolution.
            awaitCondition { engine.starts >= 1 }
            engine.emit(EngineEvent.Running)
            runCurrent()
            c.stop()
            runCurrent()
            val text = log.lines.joinToString("\n")
            assertTrue("start" in text && "connected" in text && "stop" in text, text)
        }

    @Test
    fun stopBeforeQueuedStartRunsSkipsTheEngineStart() =
        runTest {
            val c = controller(scope = backgroundScope)
            // Neither coroutine has run yet — start() only queued its
            // engine.start() behind the lock, and stop() sets Disconnecting
            // synchronously before it queues its own engine.stop().
            c.start(VLESS)
            c.stop()
            runCurrent()
            assertEquals(0, engine.starts)
            assertEquals(VpnState.Disconnected, c.state.value)
        }

    @Test
    fun runningDuringStopDoesNotResurrectConnected() =
        runTest {
            val stopGate = CompletableDeferred<Unit>()
            val slow = SlowStopEngine(stopGate)
            val c = controller(engine = slow, scope = backgroundScope)
            c.start(VLESS)
            slow.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), c.state.value)

            c.stop()
            runCurrent()
            assertEquals(VpnState.Disconnecting, c.state.value)

            slow.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(
                VpnState.Disconnecting,
                c.state.value,
                "a Running event during Disconnecting must not resurrect Connected",
            )

            stopGate.complete(Unit)
            runCurrent()
            assertEquals(VpnState.Disconnected, c.state.value)
        }

    @Test
    fun slowStopThenStartRunsTheQueuedStart() =
        runTest {
            val stopGate = CompletableDeferred<Unit>()
            val slow = SlowStopEngine(stopGate)
            val c = controller(engine = slow, scope = backgroundScope)
            c.start(VLESS)
            slow.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), c.state.value)
            awaitCondition { slow.starts >= 1 }

            c.stop()
            runCurrent()
            assertEquals(VpnState.Disconnecting, c.state.value)

            // The UI's timeout expired before the slow stop returned: the
            // caller starts again while stop() still holds the lock.
            c.start(VLESS)
            runCurrent()
            assertEquals(1, slow.starts, "the queued start is blocked behind the in-flight stop()")

            stopGate.complete(Unit)
            runCurrent()
            awaitCondition { slow.starts >= 2 }

            assertEquals(2, slow.starts, "the newer start must run, not be clobbered by the slow stop")
            assertEquals(1, slow.stops)
            assertEquals(VpnState.Connecting, c.state.value)
        }

    @Test
    fun stopFailureThenQueuedStartDoesNotRun() =
        runTest {
            val throwing = ThrowingStopEngine()
            val c = controller(engine = throwing, scope = backgroundScope)
            c.start(VLESS)
            throwing.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), c.state.value)
            awaitCondition { throwing.starts >= 1 }

            c.stop()
            c.start(VLESS)
            runCurrent()

            val state = assertIs<VpnState.Error>(c.state.value)
            assertTrue("boom" in state.reason, state.reason)
            assertEquals(1, throwing.starts, "a start queued behind a failed stop must not run")
        }

    @Test
    fun runningWhileErrorDoesNotResurrectConnected() =
        runTest {
            val throwing = ThrowingStopEngine()
            val c = controller(engine = throwing, scope = backgroundScope)
            c.start(VLESS)
            throwing.emit(EngineEvent.Running)
            runCurrent()
            c.stop()
            runCurrent()
            val errorState = assertIs<VpnState.Error>(c.state.value)

            throwing.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(errorState, c.state.value, "a Running event must not overwrite a sticky Error")
        }

    @Test
    fun runningWhileConnectedDoesNotResetTraffic() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS)
            engine.emit(EngineEvent.Running)
            engine.emit(EngineEvent.Traffic(uploadBytes = 100, downloadBytes = 200))
            runCurrent()
            engine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(uploadBytes = 100, downloadBytes = 200), c.state.value)
        }

    @Test
    fun rapidDoubleStartOnlyTheNewestRuns() =
        runTest {
            val c = controller(scope = backgroundScope)
            c.start(VLESS)
            c.start(VLESS)
            awaitCondition { engine.starts >= 1 }
            assertEquals(1, engine.starts, "only the newest of two queued starts should reach the engine")
        }

    @Test
    fun adoptedSaysWhetherConnectedWasFoundOrStarted() =
        runTest {
            engine.current = EngineState(running = true, uploadBytes = 1, downloadBytes = 1)
            val c = controller(scope = backgroundScope)
            runCurrent()
            assertIs<VpnState.Connected>(c.state.value)
            assertTrue(c.adopted.value, "a session found at startup is adopted")
            c.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            assertFalse(c.adopted.value, "a start of our own clears it before Connecting is published")
        }

    @Test
    fun adoptsARunningSessionOnConstruction() =
        runTest {
            engine.current = EngineState(running = true, uploadBytes = 12, downloadBytes = 34)
            val c = controller(scope = backgroundScope)
            runCurrent()
            assertEquals(VpnState.Connected(uploadBytes = 12, downloadBytes = 34), c.state.value)
            assertTrue(log.lines.any { "adopted" in it })
        }

    @Test
    fun staysDisconnectedWhenTheEngineKnowsOfNoSession() =
        runTest {
            engine.current = null
            val c = controller(scope = backgroundScope)
            runCurrent()
            assertEquals(VpnState.Disconnected, c.state.value)
        }

    private class RecordingLog : SessionLog {
        val lines = CopyOnWriteArrayList<String>()

        override fun append(line: String) {
            lines += line
        }
    }

    /** Like [FakeEngine], but [stop] suspends until the test completes [stopGate]. */
    private class SlowStopEngine(
        private val stopGate: CompletableDeferred<Unit>,
    ) : TunnelEngine {
        private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
        override val resolvesProxy: Boolean = true
        override val events: Flow<EngineEvent> = flow
        var starts = 0
        var stops = 0

        override suspend fun start(plan: TunnelPlan) {
            starts++
        }

        override suspend fun stop() {
            stopGate.await()
            stops++
        }

        fun emit(event: EngineEvent) {
            check(flow.tryEmit(event))
        }
    }

    /** Like [FakeEngine], but [start] throws — the routine failure mode of a real engine. */
    private class ThrowingStartEngine : TunnelEngine {
        private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
        override val resolvesProxy: Boolean = true
        override val events: Flow<EngineEvent> = flow

        override suspend fun start(plan: TunnelPlan): Unit = error("boom")

        override suspend fun stop() = Unit
    }

    /** Like [FakeEngine], but [stop] throws — the failure this class must survive without lying. */
    private class ThrowingStopEngine : TunnelEngine {
        private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
        override val resolvesProxy: Boolean = true
        override val events: Flow<EngineEvent> = flow
        var starts = 0

        override suspend fun start(plan: TunnelPlan) {
            starts++
        }

        override suspend fun stop(): Unit = error("boom")

        fun emit(event: EngineEvent) {
            check(flow.tryEmit(event))
        }
    }

    private class FakeEngine : TunnelEngine {
        private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
        override val events: Flow<EngineEvent> = flow
        override var resolvesProxy: Boolean = true
        var starts = 0
        var stops = 0
        var current: EngineState? = null
        var lastPlan: TunnelPlan? = null
        var capabilities: Set<String> = emptySet()

        /** Every start and stop, in the order the engine saw them. */
        val calls = CopyOnWriteArrayList<String>()

        /** When set, every start is counted and then rejected with it. */
        var startFailure: Throwable? = null

        /** When set, the next [capabilities] call waits on it — an engine slow to answer. */
        var capabilityGate: CompletableDeferred<Unit>? = null

        override suspend fun start(plan: TunnelPlan) {
            starts++
            lastPlan = plan
            calls += "start"
            startFailure?.let { throw it }
        }

        override suspend fun stop() {
            stops++
            calls += "stop"
        }

        override suspend fun currentState() = current

        override suspend fun capabilities(): Set<String> {
            capabilityGate?.await()
            return capabilities
        }

        fun emit(event: EngineEvent) {
            check(flow.tryEmit(event))
        }
    }
}
