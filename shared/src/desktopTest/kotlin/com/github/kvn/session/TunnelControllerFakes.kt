package com.github.kvn.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

// The engines, the log and the waits that TunnelControllerTest and
// TunnelControllerSettleTest drive; in their own file so each test class
// stays within the size the gate allows.

internal class RecordingLog : SessionLog {
    val lines = CopyOnWriteArrayList<String>()

    override fun append(line: String) {
        lines += line
    }
}

/** Like [FakeEngine], but [stop] suspends until the test completes [stopGate]. */
internal class SlowStopEngine(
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
internal class ThrowingStartEngine : TunnelEngine {
    private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
    override val resolvesProxy: Boolean = true
    override val events: Flow<EngineEvent> = flow

    override suspend fun start(plan: TunnelPlan): Unit = error("boom")

    override suspend fun stop() = Unit

    fun emit(event: EngineEvent) {
        check(flow.tryEmit(event))
    }
}

/** [stop] waits for [stopGate] and then throws: a stop that fails while other requests have queued behind it. */
internal class GatedThrowingStopEngine(
    private val stopGate: CompletableDeferred<Unit>,
) : TunnelEngine {
    private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
    override val resolvesProxy: Boolean = true
    override val events: Flow<EngineEvent> = flow
    var starts = 0

    override suspend fun start(plan: TunnelPlan) {
        starts++
    }

    override suspend fun stop() {
        stopGate.await()
        error("stop timed out")
    }
}

/** Like [FakeEngine], but [stop] throws — the failure this class must survive without lying. */
internal class ThrowingStopEngine : TunnelEngine {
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

internal class FakeEngine : TunnelEngine {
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
internal suspend fun TestScope.awaitCondition(condition: () -> Boolean) {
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

internal fun awaitReal(condition: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REAL_WAIT_TIMEOUT_MS)
    while (!condition() && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
    return condition()
}
