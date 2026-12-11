package com.github.kvn.desktopApp.vpn

import com.github.kvn.session.EngineEvent
import com.github.kvn.session.TunnelEngine
import com.github.kvn.session.TunnelPlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A scripted engine for UI work, chosen only by `KVN_SIMULATED_ENGINE=true`
 * (`simulationRequested`) because it reports a connection and carries
 * nothing: [EngineEvent.Running] after [connectDelay],
 * then [EngineEvent.Traffic] every [tick] with counters advanced by a
 * jittered rate. Never dies; nothing forces it to.
 *
 * Runs on the caller's [scope] so the test dispatcher's virtual clock drives
 * it; the app hands it a Default-dispatcher scope.
 */
class SimulatedEngine(
    private val scope: CoroutineScope,
    private val connectDelay: Duration = DEFAULT_CONNECT_DELAY,
    private val tick: Duration = DEFAULT_TICK,
    private val random: Random = Random.Default,
    private val capabilities: Set<String> = emptySet(),
) : TunnelEngine {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = EVENT_BUFFER)
    override val events: Flow<EngineEvent> = _events.asSharedFlow()

    /** A simulation dials nothing, so the controller must not look anything up for it — it may be offline. */
    override val resolvesProxy: Boolean = false

    private var script: Job? = null

    /** The simulation reads nothing of the plan; a real engine's start is entirely about it. */
    override suspend fun start(plan: TunnelPlan) {
        script?.cancelAndJoin()
        script =
            scope.launch {
                delay(connectDelay)
                _events.emit(EngineEvent.Running)
                var up = 0L
                var down = 0L
                while (true) {
                    delay(tick)
                    val perSecond = random.nextLong(MIN_DOWN_BYTES_PER_SECOND, MAX_DOWN_BYTES_PER_SECOND)
                    down += perSecond * tick.inWholeMilliseconds / MILLIS_PER_SECOND
                    up += perSecond / UPLOAD_DIVISOR * tick.inWholeMilliseconds / MILLIS_PER_SECOND
                    _events.emit(EngineEvent.Traffic(uploadBytes = up, downloadBytes = down))
                }
            }
    }

    override suspend fun stop() {
        script?.cancelAndJoin()
        script = null
    }

    // currentState() is inherited as null: a simulation has no session that
    // outlives the process, so there is never anything to adopt.

    /** Whatever the test or the host asked for — a simulation has no host to ask. */
    override suspend fun capabilities(): Set<String> = capabilities

    private companion object {
        val DEFAULT_CONNECT_DELAY = 1500.milliseconds
        val DEFAULT_TICK = 1.seconds
        const val EVENT_BUFFER = 16
        const val MILLIS_PER_SECOND = 1000L
        const val MIN_DOWN_BYTES_PER_SECOND = 40L * 1024
        const val MAX_DOWN_BYTES_PER_SECOND = 400L * 1024
        const val UPLOAD_DIVISOR = 10
    }
}
