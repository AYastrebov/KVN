package com.github.kvn.desktopApp.daemon

import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.OutdatedHelper
import com.github.kvn.engine.OutdatedHelperException
import com.github.kvn.session.EngineEvent
import com.github.kvn.session.TunnelPlan
import com.github.kvn.vpn.VpnWarning
import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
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
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.HelloReply
import shoes.daemon.v1.HelloRequest
import shoes.daemon.v1.StartReply
import shoes.daemon.v1.StartRequest
import shoes.daemon.v1.Stats
import shoes.daemon.v1.StatsRequest
import shoes.daemon.v1.Status
import shoes.daemon.v1.StatusRequest
import shoes.daemon.v1.StatusState
import shoes.daemon.v1.StopReply
import shoes.daemon.v1.StopReplyOutcome
import shoes.daemon.v1.StopRequest
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import io.grpc.Status as GrpcStatus
import java.nio.file.Paths as NioPaths

/**
 * Real wall-clock budget for [ShoesDaemonEngineTest.awaitCondition] —
 * generous because it is only ever exercised on CI/dev hardware, never on
 * the fast path.
 */
private const val REAL_WAIT_TIMEOUT_MS = 5000L

/**
 * Backoff short enough that the reconnect-loop tests do not need to wait
 * out the production default (500 ms doubling to 15 s) under a real-time
 * escape; passed to [ShoesDaemonEngine]'s `initialBackoffMs` constructor
 * parameter instead of a sleep.
 */
private const val SHORT_BACKOFF_MS = 5L

/**
 * How many fruitless resubscribe rounds
 * [ShoesDaemonEngineTest.aStreamThatIsAlwaysRejectedBacksOffInsteadOfSpinning]
 * watches before judging. Enough that doubling has pulled clearly away from a
 * flat delay; small enough that the virtual clock never approaches the cap.
 */
private const val FRUITLESS_ROUNDS_TO_OBSERVE = 6

/**
 * A dispatcher genuinely backed by a real thread, for waits that must
 * survive `runTest`'s virtual time — see [ShoesDaemonEngineTest.awaitCondition]'s
 * KDoc for why plain `Dispatchers.Default` is not enough on its own.
 *
 * `InjectDispatcher` normally exists so production code takes its dispatcher
 * as a parameter rather than hardcoding one, but that guidance is about
 * *production* code; this is test-only code whose entire purpose is to name
 * a specific real dispatcher to escape `runTest`'s virtual one, per
 * kotlinx-coroutines-test's own advice on the subject.
 */
@Suppress("InjectDispatcher")
private val realWaitDispatcher = Dispatchers.Default.limitedParallelism(1)

@OptIn(ExperimentalCoroutinesApi::class)
class ShoesDaemonEngineTest {
    private var startRequest: StartRequest? = null

    /**
     * One entry per `WatchStatus` subscription, in order — the engine's
     * status watch is persistent (see [ShoesDaemonEngine]'s KDoc) and
     * resubscribes after every drop, so a test that exercises a drop needs a
     * *second*, independently controllable stream, not just the first one's
     * replacement content. [Channel.close] with a cause is how a test drops
     * a stream; without a cause it would be a graceful completion, which
     * this engine treats identically (see `watchStatusForever`'s KDoc).
     *
     * CopyOnWriteArrayList, not mutableListOf: appended from whatever thread
     * the in-process server lands the subscription on, size-polled from the
     * test's wait loop — a plain list is a data race even when it happens to
     * pass.
     */
    private val watchStatusChannels = java.util.concurrent.CopyOnWriteArrayList<Channel<Status>>()

    /** What `GetStatus` answers during a reconnect — set by a test before triggering a drop. */
    @Volatile
    private var statusReply: Status = Status.newBuilder().setState(StatusState.STOPPED).build()

    /**
     * What `Hello` answers. Protocol 1 by default, because that is what a
     * daemon this build can talk to says; a test that wants a mismatch or an
     * unreachable daemon replaces this.
     */
    @Volatile
    private var helloReply: () -> HelloReply = {
        HelloReply
            .newBuilder()
            .setProtocol(PROTOCOL_VERSION)
            .setDaemonVersion("0.2.20")
            .setEngineVersion("0.2.20")
            .build()
    }

    /** Counts `Hello` calls, so a test can prove `Start` was never reached. */
    private val helloCalls = AtomicInteger(0)

    /**
     * When set, every `WatchStatus` subscription fails with it the instant it
     * is opened, and [watchStatusAttempts] counts the tries — the shape of a
     * daemon that answers `GetStatus` but refuses streams.
     */
    @Volatile
    private var watchStatusFailure: StatusException? = null
    private val watchStatusAttempts = AtomicInteger(0)

    /**
     * Counts `WatchStats` subscriptions currently open — incremented on
     * subscribe, decremented when the collector (client-side) cancels. Exists
     * for [connectDisconnectConnectLeavesExactlyOneLiveStatsCollector]: the
     * bug it catches is a leaked collector per connect/disconnect cycle,
     * which only a live count (not a monotonically increasing call count)
     * can prove absent.
     */
    private val activeStatsCollectors = AtomicInteger(0)

    /** What the daemon answers a Stop with. */
    @Volatile
    private var stopOutcome: StopReplyOutcome = StopReplyOutcome.RELEASED

    private val name = InProcessServerBuilder.generateName()
    private val server =
        InProcessServerBuilder
            .forName(name)
            .directExecutor()
            .addService(
                object : DaemonGrpcKt.DaemonCoroutineImplBase() {
                    override suspend fun hello(request: HelloRequest): HelloReply {
                        helloCalls.incrementAndGet()
                        return helloReply()
                    }

                    override suspend fun start(request: StartRequest): StartReply {
                        startRequest = request
                        return StartReply.getDefaultInstance()
                    }

                    override suspend fun stop(request: StopRequest): StopReply =
                        StopReply.newBuilder().setOutcome(stopOutcome).build()

                    override fun watchStatus(request: StatusRequest): Flow<Status> {
                        watchStatusAttempts.incrementAndGet()
                        watchStatusFailure?.let { failure -> return flow { throw failure } }
                        val channel = Channel<Status>(Channel.BUFFERED)
                        watchStatusChannels += channel
                        return channel.receiveAsFlow()
                    }

                    override fun watchStats(request: StatsRequest): Flow<Stats> =
                        callbackFlow {
                            activeStatsCollectors.incrementAndGet()
                            awaitClose { activeStatsCollectors.decrementAndGet() }
                        }

                    override suspend fun getStatus(request: StatusRequest): Status = statusReply
                },
            ).build()
            .start()
    private val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
    private val paths = DesktopPaths(Path(SystemTemporaryDirectory, "kvn-eng-${Random.nextInt()}")).ensureExists()

    /** A plan for a literal-addressed server: 203.0.113.7 to exclude, Cloudflare's pair to advertise. */
    private fun session() =
        TunnelPlan.of(
            TunnelPlan.parse("vless://00000000-0000-0000-0000-000000000000@203.0.113.7:443?security=none"),
            DnsChoice.Preset(DnsProvider.Cloudflare),
            platformCarriesIpv6 = false,
        )

    /**
     * Waits for [condition] to hold, escaping `runTest`'s virtual dispatcher
     * to do it.
     *
     * The in-process gRPC stack (even built with `directExecutor()` on both
     * ends) does real work — subscribing a stream, delivering an item,
     * tearing one down — from its own internal thread hop, not from a
     * continuation queued on this test's virtual dispatcher. No number of
     * `runCurrent()`/`advanceUntilIdle()` calls on their own can be trusted
     * to observe that: confirmed by instrumenting the server's
     * `watchStatus()` override, which fires within `runCurrent()`/
     * `advanceUntilIdle()`, while a subscription count observed right after
     * either call still read 0, becoming 1 only once actually awaited from
     * real time. [ShoesDaemonEngine]'s own reconnect backoff (`delay(...)`)
     * adds a second, ordinary reason a bare `runCurrent()` is not enough:
     * that delay is virtual and needs the scheduler advanced, which
     * `runCurrent()` alone does not do unless the deadline has already
     * passed — this loop's `runCurrent()` call handles the ordinary
     * virtual-time case and the real-time escape below handles the rest.
     *
     * Bounded, not a sleep: either [condition] becomes true promptly and this
     * returns immediately, or the real timeout fails the test loudly rather
     * than racing silently. The loop body must itself suspend (`yield()`) —
     * `runCurrent()` is not a suspending call, so a loop of `runCurrent()`
     * alone has no suspension point for `withTimeout` to act on and would
     * spin forever on a condition that never becomes true, rather than
     * actually timing out.
     *
     * `RedundantSuspendModifier` is a false positive here: the body's only
     * statement is a call to `withContext`, which is itself `suspend` — the
     * rule does not use full type resolution and does not credit calls
     * reached only through a trailing-lambda argument.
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

    @AfterTest
    fun cleanUp() {
        channel.shutdownNow()
        server.shutdownNow()
    }

    @Test
    fun sendsTheServerAddressAsAnExclusionAndTheResolvers() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)

            engine.start(session())
            runCurrent()

            assertEquals(listOf("203.0.113.7"), startRequest?.excludeList?.toList())
            assertEquals(listOf("1.1.1.1", "1.0.0.1"), startRequest?.dnsList?.toList())
        }

    /**
     * The daemon takes the YAML in the request; the file beside it is the
     * diagnostic copy a user pastes into a report. Same bytes, owner-only,
     * written after the handshake and before the request goes out.
     */
    @Test
    fun startWritesTheDiagnosticYamlOwnerOnly() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)

            engine.start(session())
            runCurrent()

            val written = SystemFileSystem.source(paths.configYaml).buffered().use { it.readString() }
            assertEquals(startRequest?.yaml, written)
            assertTrue(written.startsWith("- device_fd: 0"), written)
            val permissions =
                runCatching { Files.getPosixFilePermissions(NioPaths.get(paths.configYaml.toString())) }.getOrNull()
            if (permissions != null) assertEquals("rw-------", PosixFilePermissions.toString(permissions))
        }

    @Test
    fun runningBecomesARunningEvent() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            awaitCondition { watchStatusChannels.isNotEmpty() }

            engine.start(session())
            watchStatusChannels[0].send(Status.newBuilder().setState(StatusState.RUNNING).build())
            awaitCondition { seen.contains(EngineEvent.Running) }

            assertTrue(seen.contains(EngineEvent.Running), "$seen")
        }

    @Test
    fun aRequestedStopIsNotADeath() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            awaitCondition { watchStatusChannels.isNotEmpty() }

            engine.start(session())
            watchStatusChannels[0].send(
                Status
                    .newBuilder()
                    .setState(StatusState.STOPPED)
                    .setReason("requested")
                    .build(),
            )
            // No positive signal to await here — a requested stop produces
            // no event at all, by design (see ShoesDaemonEngine.handleLiveStatus's
            // KDoc). Follow it with a second, ordinary status the engine
            // does turn into an event, and wait for that instead: once it
            // has arrived, the STOPPED/requested status (sent first, on the
            // same ordered stream) has already been processed one way or
            // the other, so its absence from `seen` is settled, not merely
            // not-yet-observed.
            watchStatusChannels[0].send(Status.newBuilder().setState(StatusState.RUNNING).build())
            awaitCondition { seen.contains(EngineEvent.Running) }

            assertTrue(seen.none { it is EngineEvent.Died }, "$seen")
        }

    @Test
    fun aStopWithAReasonIsADeath() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            awaitCondition { watchStatusChannels.isNotEmpty() }

            engine.start(session())
            watchStatusChannels[0].send(
                Status
                    .newBuilder()
                    .setState(StatusState.STOPPED)
                    .setReason("handshake failed")
                    .build(),
            )
            awaitCondition { seen.isNotEmpty() }

            assertEquals(EngineEvent.Died("handshake failed"), seen.last())
        }

    @Test
    fun currentStateReportsARunningSession() =
        runTest {
            statusReply =
                Status
                    .newBuilder()
                    .setState(StatusState.RUNNING)
                    .setUploadBytes(7)
                    .setDownloadBytes(9)
                    .build()
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)

            val state = engine.currentState()

            assertEquals(true, state?.running)
            assertEquals(7L, state?.uploadBytes)
            assertEquals(9L, state?.downloadBytes)
        }

    @Test
    fun streamDropWhileRunningResubscribesWithoutDeath() =
        runTest {
            // GetStatus answers RUNNING for the reconnect round this drop
            // triggers — the session is still alive, only the stream broke.
            statusReply = Status.newBuilder().setState(StatusState.RUNNING).build()
            val engine =
                ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths, initialBackoffMs = SHORT_BACKOFF_MS)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            awaitCondition { watchStatusChannels.isNotEmpty() }

            watchStatusChannels[0].send(Status.newBuilder().setState(StatusState.RUNNING).build())
            awaitCondition { seen.contains(EngineEvent.Running) }

            watchStatusChannels[0].close(RuntimeException("stream dropped"))
            awaitCondition { watchStatusChannels.size >= 2 }
            assertTrue(
                seen.none { it is EngineEvent.Died },
                "a connection failure alone must not report a death: $seen",
            )

            // The resubscribed stream now reports the tunnel itself failed.
            watchStatusChannels[1].send(
                Status
                    .newBuilder()
                    .setState(StatusState.STOPPED)
                    .setReason("handshake failed")
                    .build(),
            )
            awaitCondition { seen.any { it is EngineEvent.Died } }

            assertEquals(EngineEvent.Died("handshake failed"), seen.last())
        }

    @Test
    fun streamDropThenStatusSaysStoppedWithReasonIsADeath() =
        runTest {
            val engine =
                ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths, initialBackoffMs = SHORT_BACKOFF_MS)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            awaitCondition { watchStatusChannels.isNotEmpty() }

            watchStatusChannels[0].send(Status.newBuilder().setState(StatusState.RUNNING).build())
            awaitCondition { seen.contains(EngineEvent.Running) }

            statusReply =
                Status
                    .newBuilder()
                    .setState(StatusState.STOPPED)
                    .setReason("handshake failed")
                    .build()
            watchStatusChannels[0].close(RuntimeException("stream dropped"))
            awaitCondition { seen.any { it is EngineEvent.Died } }

            assertEquals(EngineEvent.Died("handshake failed"), seen.last())
        }

    @Test
    fun streamDropThenStoppedRequestedWithoutOurStopIsADeath() =
        runTest {
            // Nobody here ever calls engine.stop() — stopRequested stays
            // false — yet GetStatus reports the "requested" shape of
            // STOPPED. That combination is what a daemon restart looks
            // like from this client's side: a fresh idle session, gone
            // without anyone here having asked for it.
            val engine =
                ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths, initialBackoffMs = SHORT_BACKOFF_MS)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            awaitCondition { watchStatusChannels.isNotEmpty() }

            watchStatusChannels[0].send(Status.newBuilder().setState(StatusState.RUNNING).build())
            awaitCondition { seen.contains(EngineEvent.Running) }

            statusReply =
                Status
                    .newBuilder()
                    .setState(StatusState.STOPPED)
                    .setReason("requested")
                    .build()
            watchStatusChannels[0].close(RuntimeException("stream dropped"))
            awaitCondition { seen.any { it is EngineEvent.Died } }

            assertEquals(EngineEvent.Died(null), seen.last())
        }

    @Test
    fun aStopWithNoReasonAtAllIsStillADeath() =
        runTest {
            // The daemon stopped and did not say why. Swallowing this left
            // the UI showing Connected over a tunnel carrying nothing — and
            // the reconnect path (streamDropThenStoppedRequestedWithoutOurStop
            // above) has always called the same shape a death.
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            awaitCondition { watchStatusChannels.isNotEmpty() }

            engine.start(session())
            watchStatusChannels[0].send(Status.newBuilder().setState(StatusState.RUNNING).build())
            awaitCondition { seen.contains(EngineEvent.Running) }

            watchStatusChannels[0].send(Status.newBuilder().setState(StatusState.STOPPED).build())
            awaitCondition { seen.any { it is EngineEvent.Died } }

            assertEquals(EngineEvent.Died(null), seen.last())
        }

    @Test
    fun aDaemonSpeakingAnotherProtocolIsRefusedBeforeStart() =
        runTest {
            helloReply = {
                HelloReply
                    .newBuilder()
                    .setProtocol(2)
                    .setDaemonVersion("9.9.9")
                    .build()
            }
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)

            val failure = assertFailsWith<DaemonFailure> { engine.start(session()) }

            val message = failure.message.orEmpty()
            assertTrue("2" in message && "1" in message, "both versions should be named: $message")
            assertTrue("9.9.9" in message, "the daemon's own version should be named: $message")
            assertEquals(1, helloCalls.get(), "the handshake must precede Start, not follow it")
            assertEquals(null, startRequest, "a config must not be handed to a daemon we cannot talk to")
            assertFalse(
                SystemFileSystem.exists(paths.configYaml),
                "a refused handshake must leave no credential-bearing diagnostic copy behind",
            )
        }

    private fun daemonWith(
        engineVersion: String,
        vararg capabilities: String,
    ): () -> HelloReply =
        {
            HelloReply
                .newBuilder()
                .setProtocol(PROTOCOL_VERSION)
                .setDaemonVersion(engineVersion)
                .setEngineVersion(engineVersion)
                .addAllCapabilities(capabilities.toList())
                .build()
        }

    /** A dual-stack WireGuard peer: the one kind of session that carries v6. */
    private fun carryingSession() =
        TunnelPlan.of(
            TunnelPlan.parse(
                """
                [Interface]
                PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
                Address = 10.0.0.2/32, fd00::2/128

                [Peer]
                PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
                Endpoint = 203.0.113.7:51820
                AllowedIPs = 0.0.0.0/0, ::/0
                """.trimIndent(),
            ),
            DnsChoice.Preset(DnsProvider.Cloudflare),
            platformCarriesIpv6 = true,
        )

    /**
     * shoes before 0.9.3 accepts a blocked connection and then closes it, so
     * on a daemon that routes v6 in, a session that drops v6 would fail every
     * dual-stack site. Refused before Start, with the version and the way
     * out named, and no config handed over.
     */
    @Test
    fun aSessionThatDropsIpv6IsRefusedOnAnOldEngineThatRoutesIpv6In() =
        runTest {
            helloReply = daemonWith("0.9.2", "routes", "dns", "ipv6")
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)

            val failure = assertFailsWith<OutdatedHelperException> { engine.start(session()) }

            // Structured, so each surface words it in the user's language.
            assertEquals(OutdatedHelper("0.9.2", "0.9.3"), failure.outdated)
            assertEquals(null, startRequest, "no config may reach an engine that would break every v6 site")
        }

    @Test
    fun aSessionThatDropsIpv6StartsOnAnEngineThatResetsTheSyn() =
        runTest {
            helloReply = daemonWith("0.9.3", "routes", "dns", "ipv6")
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)

            engine.start(session())
            runCurrent()

            assertNotNull(startRequest)
        }

    @Test
    fun anOldEngineIsFineWhereItRejectsIpv6OrTheSessionCarriesIt() =
        runTest {
            // Without the capability the daemon installs reject routes: v6 fails fast.
            helloReply = daemonWith("0.8.0", "routes", "dns")
            ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths).start(session())
            runCurrent()
            assertNotNull(startRequest)

            // A carried session never meets the ::/0 block.
            startRequest = null
            helloReply = daemonWith("0.9.2", "routes", "dns", "ipv6")
            ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths).start(carryingSession())
            runCurrent()
            assertNotNull(startRequest)
        }

    @Test
    fun anUnreachableDaemonSaysSoRatherThanBlamingRoutes() =
        runTest {
            // The regression: with no Hello first, Start was the very first
            // RPC on a channel that connects lazily, and DaemonClient.start's
            // UNAVAILABLE re-kinding turned a dead daemon into "Could not
            // configure routes or DNS."
            helloReply = { throw StatusException(GrpcStatus.UNAVAILABLE) }
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)

            val failure = assertFailsWith<DaemonFailure> { engine.start(session()) }

            assertEquals(DaemonFailure.Kind.UNAVAILABLE, failure.kind)
            assertTrue("not reachable" in failure.message.orEmpty(), failure.message.orEmpty())
            assertEquals(null, startRequest)
        }

    @Test
    fun aStreamThatIsAlwaysRejectedBacksOffInsteadOfSpinning() =
        runTest {
            // GetStatus answers, WatchStatus never does — a permission change
            // after the app started, say. The old loop reset its backoff on
            // every round because reconnect() succeeded, so it resubscribed
            // at 2 Hz forever, logging a warning each time.
            watchStatusFailure = StatusException(GrpcStatus.PERMISSION_DENIED)
            val _ =
                ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths, initialBackoffMs = SHORT_BACKOFF_MS)

            awaitCondition { watchStatusAttempts.get() >= FRUITLESS_ROUNDS_TO_OBSERVE }

            // Both numbers are read together, so a slow observer inflates
            // neither relative to the other. Doubling puts elapsed time at
            // roughly SHORT_BACKOFF_MS * (2^n - 1) after n rounds; a loop that
            // never escalates sits at SHORT_BACKOFF_MS * n, which cannot
            // clear twice that no matter how far ahead the scheduler ran.
            val rounds = watchStatusAttempts.get()
            assertTrue(
                testScheduler.currentTime > SHORT_BACKOFF_MS * rounds * 2,
                "$rounds resubscribe attempts in ${testScheduler.currentTime} ms of virtual time is not backing off",
            )
        }

    /**
     * shoes' TIMED_OUT: the daemon reverted routes and DNS but the engine
     * did not confirm it released the device. A successful stop, so no
     * throw — but said, not swallowed, which it was until this test.
     */
    @Test
    fun aStopTheDaemonCouldNotConfirmIsAWarningNotAFailure() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)
            val warnings = mutableListOf<VpnWarning>()
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { engine.warnings.toList(warnings) }
            stopOutcome = StopReplyOutcome.TIMED_OUT

            engine.start(session())
            engine.stop()
            awaitCondition { warnings.isNotEmpty() }

            assertEquals(listOf<VpnWarning>(VpnWarning.DeviceReleaseUnconfirmed), warnings)
        }

    @Test
    fun aReleasedStopWarnsOfNothing() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)
            val warnings = mutableListOf<VpnWarning>()
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { engine.warnings.toList(warnings) }

            engine.start(session())
            engine.stop()
            runCurrent()

            assertTrue(warnings.isEmpty())
        }

    @Test
    fun connectDisconnectConnectLeavesExactlyOneLiveStatsCollector() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)

            engine.start(session())
            awaitCondition { activeStatsCollectors.get() >= 1 }
            assertEquals(1, activeStatsCollectors.get())

            engine.stop()
            awaitCondition { activeStatsCollectors.get() == 0 }

            engine.start(session())
            awaitCondition { activeStatsCollectors.get() >= 1 }
            assertEquals(1, activeStatsCollectors.get(), "the first cycle's collector must not still be counted")
        }

    /**
     * The config's shape depends on what the daemon can do, so the controller
     * asks before it generates — and asks the daemon that is there *now*. A
     * remembered answer would outlive the daemon it came from: after a
     * package upgrade behind the same socket, the same engine instance must
     * report what the new daemon can do, not what the old one could.
     */
    @Test
    fun capabilitiesAreAskedOfTheDaemonEachTimeNotRemembered() =
        runTest {
            helloReply = {
                HelloReply
                    .newBuilder()
                    .setProtocol(PROTOCOL_VERSION)
                    .addAllCapabilities(listOf("routes", "dns"))
                    .build()
            }
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)
            assertEquals(setOf("routes", "dns"), engine.capabilities())

            // The daemon was replaced by one that carries IPv6.
            helloReply = {
                HelloReply
                    .newBuilder()
                    .setProtocol(PROTOCOL_VERSION)
                    .addAllCapabilities(listOf("routes", "dns", "ipv6"))
                    .build()
            }
            assertEquals(setOf("routes", "dns", "ipv6"), engine.capabilities())
            assertEquals(2, helloCalls.get(), "each ask must reach the daemon")
        }

    /**
     * A daemon that is not answering — restarting, usually — reports nothing,
     * and is asked again next time rather than being remembered as unable:
     * "nothing" makes the controller generate the shape that promises least,
     * which is the right default for one call and the wrong memory for a
     * session.
     */
    @Test
    fun aDaemonThatDoesNotAnswerHasNoCapabilitiesUntilItDoes() =
        runTest {
            helloReply = { throw StatusException(GrpcStatus.UNAVAILABLE) }
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope, paths)

            assertEquals(emptySet(), engine.capabilities())

            helloReply = {
                HelloReply
                    .newBuilder()
                    .setProtocol(PROTOCOL_VERSION)
                    .addCapabilities("ipv6")
                    .build()
            }
            assertEquals(setOf("ipv6"), engine.capabilities())
            assertEquals(2, helloCalls.get())
        }
}
