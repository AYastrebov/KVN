package com.github.kvn.desktopApp.daemon

import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.EngineEvent
import com.github.kvn.desktopApp.vpn.SessionRequest
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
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
import kotlinx.io.writeString
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.StartReply
import shoes.daemon.v1.StartRequest
import shoes.daemon.v1.Stats
import shoes.daemon.v1.StatsRequest
import shoes.daemon.v1.Status
import shoes.daemon.v1.StatusRequest
import shoes.daemon.v1.StatusState
import shoes.daemon.v1.StopReply
import shoes.daemon.v1.StopRequest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
     * Counts `WatchStats` subscriptions currently open — incremented on
     * subscribe, decremented when the collector (client-side) cancels. Exists
     * for [connectDisconnectConnectLeavesExactlyOneLiveStatsCollector]: the
     * bug it catches is a leaked collector per connect/disconnect cycle,
     * which only a live count (not a monotonically increasing call count)
     * can prove absent.
     */
    private val activeStatsCollectors = AtomicInteger(0)

    private val name = InProcessServerBuilder.generateName()
    private val server =
        InProcessServerBuilder
            .forName(name)
            .directExecutor()
            .addService(
                object : DaemonGrpcKt.DaemonCoroutineImplBase() {
                    override suspend fun start(request: StartRequest): StartReply {
                        startRequest = request
                        return StartReply.getDefaultInstance()
                    }

                    override suspend fun stop(request: StopRequest): StopReply = StopReply.getDefaultInstance()

                    override fun watchStatus(request: StatusRequest): Flow<Status> {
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

    private fun session() = SessionRequest(excludeAddress = "203.0.113.7", dnsServers = listOf("1.1.1.1"))

    /**
     * [ShoesDaemonEngine.start] reads `paths.configYaml` off disk, so every
     * test that calls it needs the file to exist first — a config-less
     * `start()` throws `FileNotFoundException` rather than exercising the
     * engine.
     */
    private fun writeConfig() {
        SystemFileSystem.sink(paths.configYaml).buffered().use { it.writeString("- device_fd: 0\n") }
    }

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
            writeConfig()
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)

            engine.start(paths, SessionRequest("203.0.113.7", listOf("1.1.1.1", "1.0.0.1")))
            runCurrent()

            assertEquals(listOf("203.0.113.7"), startRequest?.excludeList?.toList())
            assertEquals(listOf("1.1.1.1", "1.0.0.1"), startRequest?.dnsList?.toList())
        }

    @Test
    fun runningBecomesARunningEvent() =
        runTest {
            writeConfig()
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            awaitCondition { watchStatusChannels.isNotEmpty() }

            engine.start(paths, session())
            watchStatusChannels[0].send(Status.newBuilder().setState(StatusState.RUNNING).build())
            awaitCondition { seen.contains(EngineEvent.Running) }

            assertTrue(seen.contains(EngineEvent.Running), "$seen")
        }

    @Test
    fun aRequestedStopIsNotADeath() =
        runTest {
            writeConfig()
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            awaitCondition { watchStatusChannels.isNotEmpty() }

            engine.start(paths, session())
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
            writeConfig()
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            awaitCondition { watchStatusChannels.isNotEmpty() }

            engine.start(paths, session())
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
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)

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
                ShoesDaemonEngine(DaemonClient(channel), backgroundScope, initialBackoffMs = SHORT_BACKOFF_MS)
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
                ShoesDaemonEngine(DaemonClient(channel), backgroundScope, initialBackoffMs = SHORT_BACKOFF_MS)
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
                ShoesDaemonEngine(DaemonClient(channel), backgroundScope, initialBackoffMs = SHORT_BACKOFF_MS)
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
    fun connectDisconnectConnectLeavesExactlyOneLiveStatsCollector() =
        runTest {
            writeConfig()
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)

            engine.start(paths, session())
            awaitCondition { activeStatsCollectors.get() >= 1 }
            assertEquals(1, activeStatsCollectors.get())

            engine.stop()
            awaitCondition { activeStatsCollectors.get() == 0 }

            engine.start(paths, session())
            awaitCondition { activeStatsCollectors.get() >= 1 }
            assertEquals(1, activeStatsCollectors.get(), "the first cycle's collector must not still be counted")
        }
}
