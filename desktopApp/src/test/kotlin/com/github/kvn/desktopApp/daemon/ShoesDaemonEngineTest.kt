package com.github.kvn.desktopApp.daemon

import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.EngineEvent
import com.github.kvn.desktopApp.vpn.SessionRequest
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Real wall-clock budget for the awaits below — generous because it is only
 * ever exercised on CI/dev hardware, never on the fast path.
 */
private const val REAL_WAIT_TIMEOUT_MS = 5000L

/**
 * A dispatcher genuinely backed by a real thread, for waits that must
 * survive `runTest`'s virtual time — see [awaitStatusSubscriber]'s KDoc for
 * why plain `Dispatchers.Default` is not enough on its own.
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
    private val statuses = MutableSharedFlow<Status>(extraBufferCapacity = 8)
    private var startRequest: StartRequest? = null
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

                    override fun watchStatus(request: StatusRequest): Flow<Status> = statuses

                    override fun watchStats(request: StatsRequest): Flow<Stats> = emptyFlow()

                    override suspend fun getStatus(request: StatusRequest): Status =
                        Status
                            .newBuilder()
                            .setState(StatusState.RUNNING)
                            .setUploadBytes(7)
                            .setDownloadBytes(9)
                            .build()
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
     * Waits for [ShoesDaemonEngine]'s internally-launched `watch()` coroutine
     * to actually subscribe to `client.watchStatus()` before a test pushes
     * into the shared, hot [statuses] flow — otherwise the emit has no
     * collector to see it (no replay) and the value is simply lost.
     *
     * `runCurrent()` alone does not suffice: the in-process gRPC stack (even
     * built with `directExecutor()` on both ends) registers this
     * subscription — and bumps `MutableSharedFlow.subscriptionCount` — from
     * its own internal thread hop, not from a continuation queued on this
     * test's virtual dispatcher. Confirmed by instrumenting the server's
     * `watchStatus()` override: it fires within `runCurrent()`/
     * `advanceUntilIdle()`, while `statuses.subscriptionCount.value` still
     * reads 0 immediately after either call, and only becomes 1 once
     * actually awaited from real time. See [realWaitDispatcher]'s KDoc for
     * why plain `Dispatchers.Default` still throws — `runTest` intercepts it
     * too.
     *
     * `RedundantSuspendModifier` is a false positive here: the body's only
     * statement is a call to `withContext`, which is itself `suspend` — the
     * rule does not use full type resolution and does not credit calls
     * reached only through a trailing-lambda argument.
     */
    @Suppress("RedundantSuspendModifier")
    private suspend fun awaitStatusSubscriber() {
        withContext(realWaitDispatcher) {
            withTimeout(REAL_WAIT_TIMEOUT_MS) {
                statuses.subscriptionCount.first { it > 0 }
            }
        }
    }

    /**
     * Waits, using the same real-time escape as [awaitStatusSubscriber], for
     * [seen] to satisfy [condition] — the delivery of a status update to
     * this engine's `events` crosses the same real thread hop as the
     * subscription above, so a single `runCurrent()` after `emit()` cannot
     * be trusted to have already run the collector that appends to [seen].
     * Pumps `runCurrent()` on every spin so the moment the real hop lands,
     * the TestDispatcher-confined collector immediately gets to process it —
     * this is still callable here because `withContext` changes only which
     * dispatcher runs this coroutine, not the lexical `TestScope` receiver
     * `runCurrent()` resolves against.
     *
     * `RedundantSuspendModifier` is a false positive here for the same
     * reason as [awaitStatusSubscriber].
     */
    @Suppress("RedundantSuspendModifier")
    private suspend fun TestScope.awaitSeen(
        seen: List<EngineEvent>,
        condition: (List<EngineEvent>) -> Boolean,
    ) {
        if (condition(seen)) return
        withContext(realWaitDispatcher) {
            withTimeout(REAL_WAIT_TIMEOUT_MS) {
                while (!condition(seen)) {
                    runCurrent()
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
            runCurrent()

            engine.start(paths, session())
            awaitStatusSubscriber()
            statuses.emit(Status.newBuilder().setState(StatusState.RUNNING).build())
            awaitSeen(seen) { it.contains(EngineEvent.Running) }

            assertTrue(seen.contains(EngineEvent.Running), "$seen")
        }

    @Test
    fun aRequestedStopIsNotADeath() =
        runTest {
            writeConfig()
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            runCurrent()

            engine.start(paths, session())
            awaitStatusSubscriber()
            statuses.emit(
                Status
                    .newBuilder()
                    .setState(StatusState.STOPPED)
                    .setReason("requested")
                    .build(),
            )
            // No positive signal to await here — a requested stop produces
            // no event at all, by design (see ShoesDaemonEngine.watch()'s
            // KDoc). Follow it with a second, ordinary status the engine
            // does turn into an event, and wait for that instead: once it
            // has arrived, the STOPPED/requested status (emitted first, on
            // the same ordered flow) has already been processed one way or
            // the other, so its absence from `seen` is settled, not merely
            // not-yet-observed.
            statuses.emit(Status.newBuilder().setState(StatusState.RUNNING).build())
            awaitSeen(seen) { it.contains(EngineEvent.Running) }

            assertTrue(seen.none { it is EngineEvent.Died }, "$seen")
        }

    @Test
    fun aStopWithAReasonIsADeath() =
        runTest {
            writeConfig()
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            runCurrent()

            engine.start(paths, session())
            awaitStatusSubscriber()
            statuses.emit(
                Status
                    .newBuilder()
                    .setState(StatusState.STOPPED)
                    .setReason("handshake failed")
                    .build(),
            )
            awaitSeen(seen) { it.isNotEmpty() }

            assertEquals(EngineEvent.Died("handshake failed"), seen.last())
        }

    @Test
    fun currentStateReportsARunningSession() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)

            val state = engine.currentState()

            assertEquals(true, state?.running)
            assertEquals(7L, state?.uploadBytes)
            assertEquals(9L, state?.downloadBytes)
        }
}
