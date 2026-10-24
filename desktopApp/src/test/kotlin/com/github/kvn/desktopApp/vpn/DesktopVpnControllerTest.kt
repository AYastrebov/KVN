package com.github.kvn.desktopApp.vpn

import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.LogFileStore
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readString
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Named `localhost` so no test needs the network: the controller resolves the proxy before it generates. */
private const val VLESS = "vless://00000000-0000-0000-0000-000000000000@localhost:443?security=tls&sni=example.com"

/** A WireGuard peer with an IPv4 interface address only: it cannot deliver a v6 packet whatever the daemon offers. */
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

/** Rounds for the contention test; each is a fresh controller on a real multi-threaded dispatcher. */
private const val CONTENTION_ROUNDS = 150

/** Real wall-clock budget for [DesktopVpnControllerTest.awaitCondition]. */
private const val REAL_WAIT_TIMEOUT_MS = 5000L
private const val POLL_MS = 2L

/** How long a settled state is watched for a late write in the contention test. */
private const val SETTLE_MS = 20L

/**
 * A dispatcher genuinely backed by a real thread — see
 * [DesktopVpnControllerTest.awaitCondition]'s KDoc for why this is needed at
 * all. `InjectDispatcher` is a production-code rule; this is test-only code
 * whose whole purpose is naming a real dispatcher to escape `runTest`'s
 * virtual one, per kotlinx-coroutines-test's own advice on the subject.
 */
@Suppress("InjectDispatcher")
private val realWaitDispatcher = Dispatchers.Default.limitedParallelism(1)

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopVpnControllerTest {
    private val root = Path(SystemTemporaryDirectory, "kvn-ctl-${Random.nextInt()}")
    private val paths = DesktopPaths(root).ensureExists()
    private val engine = FakeEngine()
    private val log = EngineLog(LogFileStore(paths.logDir))

    @AfterTest
    fun cleanUp() {
        SystemFileSystem.list(root).forEach { SystemFileSystem.delete(it, mustExist = false) }
        SystemFileSystem.delete(root, mustExist = false)
    }

    private fun read(path: Path) = SystemFileSystem.source(path).buffered().use { it.readString() }

    /**
     * Waits for [condition] to hold, escaping `runTest`'s virtual dispatcher
     * to do it.
     *
     * `DesktopVpnController.start` resolves the proxy host via
     * `resolveHostForDesktop` — a real `InetAddress.getAllByName` lookup
     * dispatched onto `Dispatchers.Default` — before it ever reaches
     * `engine.start()`. That is a genuine hop onto a real thread, and its
     * completion resumes back onto the *test*'s virtual dispatcher, not the
     * other way around, so no number of `runCurrent()`/`advanceUntilIdle()`
     * calls on their own can be trusted to observe it: confirmed by an
     * instrumented probe where `engine.starts` still read 0 after two
     * `runCurrent()` calls and two `advanceUntilIdle()` calls back to back.
     * Any assertion that depends on `engine.start()` having actually run
     * (start counts, the captured [SessionRequest], or a state transition
     * that only a real engine call produces) needs this instead of a bare
     * `runCurrent()`.
     *
     * Bounded, not a sleep: either [condition] becomes true promptly and this
     * returns immediately, or the real timeout fails the test loudly rather
     * than racing silently. The loop body must itself suspend
     * (`yield()`) — `runCurrent()` is not a suspending call, so a loop of
     * `runCurrent()` alone has no suspension point for `withTimeout` to act
     * on and would spin forever on a condition that never becomes true,
     * rather than actually timing out.
     *
     * `RedundantSuspendModifier` is a false positive here: the body calls
     * `withContext`, itself `suspend` — the rule does not use full type
     * resolution and does not credit calls reached only through a
     * trailing-lambda argument.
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
    fun aCustomIpv6ResolverIsRefusedBeforeTheDaemonSeesIt() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(
                VLESS,
                DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "2606:4700:4700::1111"),
            )
            // Judged from the parsed link, before any lookup — but the start's coroutine still has to run.
            awaitCondition { controller.state.value is VpnState.Error }

            val state = controller.state.value
            assertTrue(state is VpnState.Error, "$state")
            assertTrue("IPv6" in state.reason, state.reason)
            assertTrue("2606:4700:4700::1111" in state.reason, state.reason)
            assertEquals(0, engine.starts, "the engine must never see the request")
        }

    /**
     * The daemon's `ipv6` capability decides the config's shape: with it,
     * IPv6 is proxied like IPv4 and a v6 resolver is reachable; without it,
     * the config drops v6 as the daemon's routes do. See
     * docs/superpowers/specs/2026-10-24-desktop-ipv6-design.md.
     */
    @Test
    fun carriesIpv6WhenTheDaemonSaysItCan() =
        runTest {
            engine.capabilities = setOf(CAPABILITY_IPV6)
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }

            val yaml = read(paths.configYaml)
            assertTrue("\"::/1\"" in yaml && "\"8000::/1\"" in yaml, yaml)
            assertFalse("::/0" in yaml, "carrying v6 writes no catch-all: $yaml")
            assertTrue("ipv6: carried" in read(LogFileStore(paths.logDir).currentPath()))
        }

    @Test
    fun dropsIpv6WhenTheDaemonDoesNotSayIt() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }

            val yaml = read(paths.configYaml)
            assertTrue("- masks: \"::/0\"" in yaml, yaml)
            assertFalse("\"::/1\"" in yaml, yaml)
            assertTrue("ipv6: dropped" in read(LogFileStore(paths.logDir).currentPath()))
        }

    /**
     * The daemon's capability says the host can route v6 into the tunnel;
     * it says nothing about whether the peer can deliver it. A WireGuard
     * profile with only an IPv4 interface address drops v6 (the generator's
     * shape) and keeps the resolver refusal, with wording that names the
     * peer rather than the daemon.
     */
    @Test
    fun anIpv4OnlyWireGuardPeerKeepsTheResolverRefusalAndDropsIpv6() =
        runTest {
            engine.capabilities = setOf(CAPABILITY_IPV6)
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(
                WIREGUARD_V4_ONLY,
                DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "2606:4700:4700::1111"),
            )
            awaitCondition { controller.state.value is VpnState.Error }
            val state = controller.state.value
            assertTrue(state is VpnState.Error, "$state")
            assertTrue("no IPv6 address" in state.reason, state.reason)
            assertEquals(0, engine.starts, "the engine must never see the request")

            controller.start(WIREGUARD_V4_ONLY, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            val yaml = read(paths.configYaml)
            assertTrue("- masks: \"::/0\"" in yaml, yaml)
            assertFalse("\"::/1\"" in yaml, yaml)
            assertTrue("dropped: the peer has no IPv6 side" in read(LogFileStore(paths.logDir).currentPath()))
        }

    @Test
    fun aCustomIpv6ResolverGoesThroughWhenIpv6IsCarried() =
        runTest {
            engine.capabilities = setOf(CAPABILITY_IPV6)
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(
                VLESS,
                DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "2606:4700:4700::1111"),
            )
            awaitCondition { engine.starts >= 1 }

            assertEquals(listOf("2606:4700:4700::1111"), engine.lastSession?.dnsServers)
        }

    /**
     * A start that resumes late from `capabilities()` must not overwrite the
     * YAML a newer start produced: the newer one is what passes the
     * generation check and starts the engine, and it must start with its own
     * config, not the old request's under its own exclusion and DNS.
     */
    @Test
    fun aSupersededStartNeverWritesItsYaml() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            val slowAnswer = CompletableDeferred<Unit>()
            engine.capabilityGate = slowAnswer
            controller.start(
                "vless://00000000-0000-0000-0000-000000000000@localhost:443?security=tls&sni=old.example",
                DnsChoice.Preset(DnsProvider.Cloudflare),
            )
            runCurrent()
            engine.capabilityGate = null
            controller.start(
                "vless://00000000-0000-0000-0000-000000000000@127.0.0.1:8443?security=tls&sni=new.example",
                DnsChoice.Preset(DnsProvider.Quad9),
            )
            awaitCondition { engine.starts >= 1 }
            assertTrue("127.0.0.1:8443" in read(paths.configYaml))

            slowAnswer.complete(Unit)
            runCurrent()
            assertEquals(1, engine.starts, "the superseded start must not reach the engine")
            val yaml = read(paths.configYaml)
            assertTrue("127.0.0.1:8443" in yaml && "old.example" !in yaml, yaml)
            assertEquals(VpnState.Connecting, controller.state.value)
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
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            val slowAnswer = CompletableDeferred<Unit>()
            engine.capabilityGate = slowAnswer
            controller.start("not a share link", DnsChoice.Preset(DnsProvider.Cloudflare))
            runCurrent()
            controller.stop()
            runCurrent()
            assertEquals(VpnState.Disconnected, controller.state.value)

            slowAnswer.complete(Unit)
            runCurrent()
            assertEquals(VpnState.Disconnected, controller.state.value, "a stale failure must not land")

            val slowRefusal = CompletableDeferred<Unit>()
            engine.capabilityGate = slowRefusal
            controller.start(VLESS, DnsChoice.Custom(type = CustomDnsType.PLAIN, ip = "2606:4700:4700::1111"))
            runCurrent()
            engine.capabilityGate = null
            controller.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.starts >= 1 }
            slowRefusal.complete(Unit)
            runCurrent()
            assertEquals(VpnState.Connecting, controller.state.value)
            engine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), controller.state.value)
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
            val controller = DesktopVpnController(racer, paths, log, scope)
            val held = CompletableDeferred<Unit>()
            racer.capabilityGate = held
            controller.start("not a share link", DnsChoice.Preset(DnsProvider.Cloudflare))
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
                controller.stop()
            } else {
                controller.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            }
            releaser.join()
            val expected = if (supersedeWithStop) VpnState.Disconnected else VpnState.Connecting
            assertTrue(
                awaitReal { controller.state.value == expected && (supersedeWithStop || racer.starts == 1) },
                "round $round: ${controller.state.value} (expected $expected, starts ${racer.starts})",
            )
            // The state must stay put once the stale request's failure has been dropped.
            Thread.sleep(SETTLE_MS)
            assertEquals(expected, controller.state.value, "round $round")
            scope.cancel()
        }
    }

    private fun awaitReal(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REAL_WAIT_TIMEOUT_MS)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
        return condition()
    }

    @Test
    fun startWritesTheFilesAndReachesConnectedOnRunning() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            runCurrent()
            assertEquals(VpnState.Connecting, controller.state.value)
            awaitCondition { engine.starts >= 1 }
            assertEquals(1, engine.starts)
            val yaml = read(paths.configYaml)
            assertTrue(yaml.startsWith("- device_fd: 0"), yaml)
            // The engine dials the literal the daemon excludes; the name stays as SNI.
            assertTrue("address: \"${engine.lastSession?.excludeAddress}:443\"" in yaml, yaml)
            assertTrue("sni_hostname: \"example.com\"" in yaml, yaml)
            engine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), controller.state.value)
        }

    @Test
    fun sendsAResolvedLiteralRatherThanTheHostname() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            // The link names localhost, which resolves without a network.
            controller.start(
                "vless://00000000-0000-0000-0000-000000000000@localhost:443?security=tls&sni=example.com",
                DnsChoice.Preset(DnsProvider.Cloudflare),
            )
            runCurrent()
            awaitCondition { engine.lastSession != null }

            val sent = engine.lastSession
            assertNotNull(sent)
            assertNotEquals("localhost", sent.excludeAddress, "the daemon needs a literal, not a name")
            assertFalse(':' in sent.excludeAddress, "IPv6 is refused by the daemon: ${sent.excludeAddress}")
            // The engine dials the same literal the route excludes, and TLS still greets the name.
            val yaml = read(paths.configYaml)
            assertTrue("address: \"${sent.excludeAddress}:443\"" in yaml, yaml)
            assertFalse("localhost:443" in yaml, "a hostname in the YAML makes shoes resolve it through the tunnel")
            assertTrue("sni_hostname: \"example.com\"" in yaml, yaml)
        }

    /**
     * The AmneziaWG peer case that found this: an `Endpoint` by name. The
     * engine must be handed the resolved literal, or it resolves the name
     * itself through a resolver already pointed into the tunnel.
     */
    @Test
    fun aWireGuardEndpointByNameIsHandedToTheEngineAsTheExcludedLiteral() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            val byName = WIREGUARD_V4_ONLY.replace("127.0.0.1:51820", "localhost:51820")
            controller.start(byName, DnsChoice.Preset(DnsProvider.Cloudflare))
            awaitCondition { engine.lastSession != null }
            val sent = assertNotNull(engine.lastSession)
            val yaml = read(paths.configYaml)
            assertTrue("address: \"${sent.excludeAddress}:51820\"" in yaml, yaml)
            assertFalse("localhost" in yaml, yaml)
            val logged = read(LogFileStore(paths.logDir).currentPath())
            assertTrue("start requested for localhost (${sent.excludeAddress}):51820" in logged, logged)
        }

    @Test
    fun sendsTheChosenResolvers() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS, DnsChoice.Preset(DnsProvider.Quad9))
            runCurrent()
            awaitCondition { engine.lastSession != null }

            assertEquals(
                DnsChoice.Preset(DnsProvider.Quad9).advertisedIps(),
                engine.lastSession?.dnsServers,
            )
        }

    @Test
    fun writesOnlyTheConfigFile() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            // The YAML lands right before the engine starts, not at prepare().
            awaitCondition { engine.starts >= 1 }

            val names = SystemFileSystem.list(root).map { it.name }.toSet()
            assertTrue(DesktopPaths.CONFIG_YAML in names, "$names")
            assertFalse("dns-servers.txt" in names, "the daemon takes resolvers in the request: $names")
        }

    @Test
    fun trafficUpdatesTheCounters() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS)
            engine.emit(EngineEvent.Running)
            engine.emit(EngineEvent.Traffic(uploadBytes = 10, downloadBytes = 20))
            runCurrent()
            assertEquals(VpnState.Connected(uploadBytes = 10, downloadBytes = 20), controller.state.value)
        }

    @Test
    fun deathWhileConnectedBecomesError() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS)
            engine.emit(EngineEvent.Running)
            engine.emit(EngineEvent.Died("handshake timeout"))
            runCurrent()
            val state = assertIs<VpnState.Error>(controller.state.value)
            assertEquals("handshake timeout", state.reason)
        }

    @Test
    fun deathAfterStopStaysDisconnected() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS)
            engine.emit(EngineEvent.Running)
            runCurrent()
            controller.stop()
            runCurrent()
            assertEquals(VpnState.Disconnected, controller.state.value)
            assertEquals(1, engine.stops)
            engine.emit(EngineEvent.Died(null))
            runCurrent()
            assertEquals(VpnState.Disconnected, controller.state.value)
        }

    @Test
    fun engineStartFailureBecomesError() =
        runTest {
            val throwingEngine = ThrowingStartEngine()
            val controller = DesktopVpnController(throwingEngine, paths, log, backgroundScope)
            controller.start(VLESS)
            runCurrent()
            awaitCondition { controller.state.value !is VpnState.Connecting }
            val state = assertIs<VpnState.Error>(controller.state.value)
            assertTrue("boom" in (state.reason), state.reason)
        }

    @Test
    fun malformedLinkIsAnErrorWithoutTouchingTheEngine() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start("not a link")
            runCurrent()
            assertIs<VpnState.Error>(controller.state.value)
            assertEquals(0, engine.starts)
            assertFalse(SystemFileSystem.exists(paths.configYaml))
        }

    @Test
    fun transitionsAreLogged() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS)
            engine.emit(EngineEvent.Running)
            runCurrent()
            controller.stop()
            runCurrent()
            val text = read(Path(paths.logDir, "shoes.log"))
            assertTrue("start" in text && "connected" in text && "stop" in text, text)
        }

    @Test
    fun stopBeforeQueuedStartRunsSkipsTheEngineStart() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            // Neither coroutine has run yet — start() only queued its
            // engine.start() behind the lock, and stop() sets Disconnecting
            // synchronously before it queues its own engine.stop(). That
            // ordering is what makes this deterministic without timing
            // tricks: by the time either queued coroutine body runs, the
            // state already says the user asked to stop.
            controller.start(VLESS)
            controller.stop()
            runCurrent()
            assertEquals(0, engine.starts)
            assertEquals(VpnState.Disconnected, controller.state.value)
        }

    @Test
    fun runningDuringStopDoesNotResurrectConnected() =
        runTest {
            val stopGate = CompletableDeferred<Unit>()
            val slowStopEngine = SlowStopEngine(stopGate)
            val controller = DesktopVpnController(slowStopEngine, paths, log, backgroundScope)
            controller.start(VLESS)
            slowStopEngine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), controller.state.value)

            controller.stop()
            // stop()'s coroutine is now suspended inside engine.stop(), so the
            // controller is still Disconnecting — this is the window an
            // in-flight Running event could otherwise resurrect.
            runCurrent()
            assertEquals(VpnState.Disconnecting, controller.state.value)

            slowStopEngine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(
                VpnState.Disconnecting,
                controller.state.value,
                "a Running event during Disconnecting must not resurrect Connected",
            )

            stopGate.complete(Unit)
            runCurrent()
            assertEquals(VpnState.Disconnected, controller.state.value)
        }

    @Test
    fun slowStopThenStartRunsTheQueuedStart() =
        runTest {
            // The bug this closes: VpnViewModel.confirmSwitch() calls stop(),
            // waits up to 5s for Disconnected/Error, then calls start()
            // regardless. With a stop() slower than that timeout, the queued
            // start must not be silently dropped by a stop that finishes
            // later and clobbers Connecting back to Disconnected.
            val stopGate = CompletableDeferred<Unit>()
            val slowStopEngine = SlowStopEngine(stopGate)
            val controller = DesktopVpnController(slowStopEngine, paths, log, backgroundScope)
            controller.start(VLESS)
            slowStopEngine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), controller.state.value)
            awaitCondition { slowStopEngine.starts >= 1 }
            assertEquals(1, slowStopEngine.starts, "the initial connect's start")

            controller.stop()
            runCurrent()
            assertEquals(VpnState.Disconnecting, controller.state.value)

            // Simulates the UI's timeout expiring before the slow stop
            // returns: the caller starts again while stop() is still
            // suspended inside engine.stop(), holding the lock.
            controller.start(VLESS)
            runCurrent()
            assertEquals(1, slowStopEngine.starts, "the queued start is blocked behind the in-flight stop()")

            stopGate.complete(Unit)
            runCurrent()
            awaitCondition { slowStopEngine.starts >= 2 }

            assertEquals(2, slowStopEngine.starts, "the newer start must run, not be clobbered by the slow stop")
            assertEquals(1, slowStopEngine.stops)
            assertEquals(VpnState.Connecting, controller.state.value)
        }

    @Test
    fun stopFailureThenQueuedStartDoesNotRun() =
        runTest {
            // A failed stop leaves the engine's real state unknown. A start
            // queued behind it must not run — starting against an
            // unconfirmed stop could double-start the engine or race a
            // still-live tunnel.
            val throwingStopEngine = ThrowingStopEngine()
            val controller = DesktopVpnController(throwingStopEngine, paths, log, backgroundScope)
            controller.start(VLESS)
            throwingStopEngine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), controller.state.value)
            awaitCondition { throwingStopEngine.starts >= 1 }
            assertEquals(1, throwingStopEngine.starts, "the initial connect's start")

            controller.stop()
            controller.start(VLESS)
            runCurrent()

            val state = assertIs<VpnState.Error>(controller.state.value)
            assertTrue("boom" in state.reason, state.reason)
            assertEquals(1, throwingStopEngine.starts, "a start queued behind a failed stop must not run")
        }

    @Test
    fun runningWhileErrorDoesNotResurrectConnected() =
        runTest {
            // Error is sticky (VpnState.kt's contract): once a failed stop()
            // sets it, a re-emitted Running from a flapping engine must not
            // paper over it with a confident Connected.
            val throwingStopEngine = ThrowingStopEngine()
            val controller = DesktopVpnController(throwingStopEngine, paths, log, backgroundScope)
            controller.start(VLESS)
            throwingStopEngine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), controller.state.value)

            controller.stop()
            runCurrent()
            val errorState = assertIs<VpnState.Error>(controller.state.value)

            throwingStopEngine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(
                errorState,
                controller.state.value,
                "a Running event must not overwrite a sticky Error",
            )
        }

    @Test
    fun runningWhileConnectedDoesNotResetTraffic() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS)
            engine.emit(EngineEvent.Running)
            engine.emit(EngineEvent.Traffic(uploadBytes = 100, downloadBytes = 200))
            runCurrent()
            assertEquals(VpnState.Connected(uploadBytes = 100, downloadBytes = 200), controller.state.value)

            engine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(
                VpnState.Connected(uploadBytes = 100, downloadBytes = 200),
                controller.state.value,
                "a re-emitted Running must not reset the traffic counters",
            )
        }

    @Test
    fun rapidDoubleStartOnlyTheNewestRuns() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS)
            controller.start(VLESS)
            runCurrent()
            awaitCondition { engine.starts >= 1 }
            assertEquals(1, engine.starts, "only the newest of two queued starts should reach the engine")
        }

    @Test
    fun adoptedSaysWhetherConnectedWasFoundOrStarted() =
        runTest {
            engine.current = EngineState(running = true, uploadBytes = 1, downloadBytes = 1)
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            runCurrent()
            assertIs<VpnState.Connected>(controller.state.value)
            assertTrue(controller.adopted.value, "a session found at startup is adopted")
            controller.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            assertFalse(controller.adopted.value, "a start of our own clears it before Connecting is published")
        }

    @Test
    fun adoptsARunningSessionOnConstruction() =
        runTest {
            engine.current = EngineState(running = true, uploadBytes = 12, downloadBytes = 34)

            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            runCurrent()

            assertEquals(VpnState.Connected(uploadBytes = 12, downloadBytes = 34), controller.state.value)
        }

    @Test
    fun staysDisconnectedWhenTheEngineKnowsOfNoSession() =
        runTest {
            engine.current = null

            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            runCurrent()

            assertEquals(VpnState.Disconnected, controller.state.value)
        }

    /** Like [FakeEngine], but [stop] suspends until the test completes [stopGate]. */
    private class SlowStopEngine(
        private val stopGate: CompletableDeferred<Unit>,
    ) : DesktopEngine {
        private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
        override val events: Flow<EngineEvent> = flow
        var starts = 0
        var stops = 0

        override suspend fun start(
            paths: DesktopPaths,
            session: SessionRequest,
        ) {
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
    private class ThrowingStartEngine : DesktopEngine {
        private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
        override val events: Flow<EngineEvent> = flow

        override suspend fun start(
            paths: DesktopPaths,
            session: SessionRequest,
        ): Unit = error("boom")

        override suspend fun stop() = Unit
    }

    /** Like [FakeEngine], but [stop] throws — the routine failure mode this class must survive without lying. */
    private class ThrowingStopEngine : DesktopEngine {
        private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
        override val events: Flow<EngineEvent> = flow
        var starts = 0

        override suspend fun start(
            paths: DesktopPaths,
            session: SessionRequest,
        ) {
            starts++
        }

        override suspend fun stop(): Unit = error("boom")

        fun emit(event: EngineEvent) {
            check(flow.tryEmit(event))
        }
    }

    private class FakeEngine : DesktopEngine {
        private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
        override val events: Flow<EngineEvent> = flow
        var starts = 0
        var stops = 0
        var current: EngineState? = null
        var lastSession: SessionRequest? = null
        var capabilities: Set<String> = emptySet()

        /** When set, the next [capabilities] call waits on it — a daemon slow to answer `Hello`. */
        var capabilityGate: CompletableDeferred<Unit>? = null

        override suspend fun start(
            paths: DesktopPaths,
            session: SessionRequest,
        ) {
            starts++
            lastSession = session
        }

        override suspend fun stop() {
            stops++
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
