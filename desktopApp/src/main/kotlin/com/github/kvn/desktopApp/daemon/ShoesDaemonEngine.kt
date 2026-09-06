package com.github.kvn.desktopApp.daemon

import co.touchlab.kermit.Logger
import com.github.kvn.desktopApp.vpn.DesktopEngine
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.EngineEvent
import com.github.kvn.desktopApp.vpn.EngineState
import com.github.kvn.desktopApp.vpn.SessionRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import shoes.daemon.v1.Status
import shoes.daemon.v1.StatusState

private const val EVENT_BUFFER = 16
private const val REQUESTED = "requested"
private const val BACKOFF_MULTIPLIER = 2
private val log = Logger.withTag("KVN/Desktop/Daemon")

/**
 * A [DesktopEngine] over the `shoesd` privileged daemon.
 *
 * The daemon reports four states and this seam has three events, so two of
 * them map to nothing: `STARTING` and `STOPPING` are intervals the
 * controller is already showing as Connecting and Disconnecting, and
 * re-announcing them would be noise. `STOPPED` splits on its reason — a
 * requested stop is not a death, and only the other kind becomes
 * [EngineEvent.Died].
 *
 * The status watch is persistent, not scoped to a session: it starts in
 * [init] and outlives every [start]/[stop] pair, per the design's "Error
 * handling" section. Two reasons. First, `WatchStatus` is a gRPC stream over
 * a channel that can drop for reasons that have nothing to do with the
 * tunnel — a daemon restart, a transient local socket hiccup — so treating a
 * dropped stream itself as [EngineEvent.Died] would report a connection
 * failure as a tunnel failure; [watchStatusForever] instead backs off and
 * asks [DaemonClient.status] before deciding. Second, the daemon's
 * `WatchStatus` sends the current state first on subscribe, so watching from
 * construction — before any [start] call — is what lets a relaunched app
 * discover a session it did not start, rather than only [currentState]
 * finding out on request.
 */
class ShoesDaemonEngine(
    private val client: DaemonClient,
    private val scope: CoroutineScope,
    private val statsIntervalMs: Int = DEFAULT_STATS_INTERVAL_MS,
    private val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
) : DesktopEngine {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = EVENT_BUFFER)
    override val events: Flow<EngineEvent> = _events.asSharedFlow()

    /**
     * Set when a live status turns [EngineEvent.Running], cleared once any
     * `STOPPED` — live or discovered after a reconnect — has been handled.
     * Read only from [watchStatusForever]'s own coroutine and its callees;
     * `@Volatile` because [currentState] runs on a caller thread and the
     * class as a whole makes no single-thread claim about [scope].
     */
    @Volatile
    private var sawRunning = false

    /** Set at the top of [stop], before [DaemonClient.stop]; cleared at the top of [start]. */
    @Volatile
    private var stopRequested = false

    /**
     * The current session's stats collector — see [emitDied]'s KDoc for why
     * it does not outlive the session it was started for.
     *
     * Touched only from [start], [stop] and [emitDied]. [start]/[stop] are
     * serialised against each other by `DesktopEngine`'s contract (the
     * controller never calls one while the other is in flight); a death
     * detected in [emitDied] racing a brand new [start] is not covered by
     * that contract. This class accepted the same gap already for its
     * previous single job field, and closing it needs more than a plain
     * `var` — out of scope here.
     */
    private var sessionJob: Job? = null

    init {
        scope.launch { watchStatusForever() }
    }

    override suspend fun start(
        paths: DesktopPaths,
        session: SessionRequest,
    ) {
        stopRequested = false
        sessionJob?.cancelAndJoin()
        val yaml = SystemFileSystem.source(paths.configYaml).buffered().use { it.readString() }
        client.start(
            yaml = yaml,
            exclude = listOf(session.excludeAddress),
            dns = session.dnsServers,
        )
        sessionJob = scope.launch { watchStats() }
    }

    override suspend fun stop() {
        stopRequested = true
        // A requested stop must never later be read back as a death. With the
        // stream down, the STOPPED("requested") that would clear this flag
        // never arrives — and a reconnect poll landing between the next
        // start()'s flag reset and the daemon leaving STOPPED would otherwise
        // see stale sawRunning and report a session we ended ourselves.
        sawRunning = false
        sessionJob?.cancelAndJoin()
        sessionJob = null
        client.stop()
    }

    override suspend fun currentState(): EngineState? =
        runCatching {
            val status = client.status()
            EngineState(
                running = status.state == StatusState.RUNNING,
                uploadBytes = status.uploadBytes,
                downloadBytes = status.downloadBytes,
            )
        }.onFailure {
            if (it is CancellationException) throw it
            log.w(it) { "Could not ask the daemon for its state" }
        }.getOrNull()

    private suspend fun watchStats() {
        try {
            client.watchStats(statsIntervalMs).collect { stats ->
                _events.emit(
                    EngineEvent.Traffic(
                        uploadBytes = stats.uploadBytes,
                        downloadBytes = stats.downloadBytes,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            // Stats are decoration on a session the status watch already
            // guards: a dropped stats stream must not take sessionJob down
            // with an unhandled error, and the counters freezing is exactly
            // what the status watch's Died/reconnect path will explain.
            log.w(e) { "The stats stream ended; counters freeze until the next start" }
        }
    }

    /**
     * Runs for the engine's whole lifetime. A `WatchStatus` stream that ends
     * — by error or by graceful completion, both read the same way here — is
     * a connection failure per the design's "Error handling" section, not a
     * tunnel failure: this backs off and asks [DaemonClient.status] rather
     * than assuming the tunnel died. Only a `GetStatus` reply that says the
     * session is gone can turn into [EngineEvent.Died]; an unreachable
     * daemon just means the next round tries again, forever.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun watchStatusForever() {
        var backoff = initialBackoffMs
        while (true) {
            try {
                client.watchStatus().collect(::handleLiveStatus)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Deliberately broad: a StatusException the stream turned
                // into a DaemonFailure is the expected shape, but the
                // contract here is "any way this stream can end is a
                // connection failure, not a tunnel failure" — narrowing
                // this to DaemonFailure would silently stop backing off for
                // whatever else a broken transport can throw.
                log.w(e) { "WatchStatus stream dropped; reconnecting" }
            }
            backoff = reconnect(backoff)
        }
    }

    /** In-stream mapping: unconditional, exactly what a live status says right now. */
    private suspend fun handleLiveStatus(status: Status) {
        when (status.state) {
            StatusState.RUNNING -> {
                sawRunning = true
                _events.emit(EngineEvent.Running)
            }
            StatusState.STOPPED -> {
                if (status.reason != REQUESTED && status.reason.isNotBlank()) {
                    emitDied(status.reason)
                } else {
                    sawRunning = false
                }
            }
            else -> Unit
        }
    }

    /**
     * Polls [DaemonClient.status] with exponential backoff (doubling from
     * [initialBackoffMs], capped at [MAX_BACKOFF_MS]) until it can
     * resubscribe. Always returns [initialBackoffMs] — every path out of
     * this function resets the backoff on the way out — so the *next* drop
     * starts fresh rather than inheriting how long this one took to settle.
     * A `GetStatus` that keeps failing only makes this loop wait longer
     * between tries; it never gives up and never reports [EngineEvent.Died]
     * on unreachability alone, which would turn a dead network into a false
     * tunnel failure.
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun reconnect(initialBackoff: Long): Long {
        var backoff = initialBackoff
        while (true) {
            delay(backoff)
            val status =
                try {
                    client.status()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Deliberately broad and deliberately swallowed: per this
                    // function's contract, a status() failure of any shape
                    // only means "keep backing off", never "give up" or
                    // "report Died" — there is nothing this catch could do
                    // with the exception besides exactly what it already
                    // does below.
                    backoff = (backoff * BACKOFF_MULTIPLIER).coerceAtMost(MAX_BACKOFF_MS)
                    continue
                }
            if (status.state == StatusState.STOPPED) {
                handleGoneStatus(status)
            }
            return initialBackoffMs
        }
    }

    /**
     * A `GetStatus` reply reached after a stream drop, saying the session we
     * were watching is gone.
     *
     * The in-stream table's "requested → nothing" rule ([handleLiveStatus])
     * only holds while the stream is live: there, "requested" can only
     * describe *this* session ending because *this* client asked it to.
     * Across a reconnect gap the same string can just as easily belong to a
     * different session — the daemon restarted, and its fresh idle state
     * also reports `STOPPED` with an empty or "requested"-shaped reason,
     * with nobody around to have asked for it. Per the design's
     * error-handling section, `GetStatus` saying the session is gone wins:
     * if this client saw the session running and never asked it to stop,
     * its being gone now is a death — reported as `null` (the generic
     * "stopped unexpectedly") when the reason string looks like a request
     * nobody here actually made, rather than repeating a claim that is not
     * ours to make.
     */
    private suspend fun handleGoneStatus(status: Status) {
        if (!stopRequested && sawRunning) {
            val reason = status.reason
            emitDied(if (reason == REQUESTED || reason.isBlank()) null else reason)
        } else {
            sawRunning = false
        }
    }

    /**
     * A dead session's stats stream only produces errors, so [sessionJob]
     * comes down with the session here too, not only at [stop] — otherwise
     * a connect/disconnect/connect cycle driven entirely by daemon-side
     * deaths (never through [stop]) leaks one collector per cycle.
     *
     * `RedundantSuspendModifier` is a false positive here: the body calls
     * `cancelAndJoin()` and `_events.emit(...)`, both `suspend` — the rule
     * does not use full type resolution and does not credit every call
     * shape as suspending.
     */
    @Suppress("RedundantSuspendModifier")
    private suspend fun emitDied(reason: String?) {
        sawRunning = false
        sessionJob?.cancelAndJoin()
        sessionJob = null
        _events.emit(EngineEvent.Died(reason))
    }

    private companion object {
        const val DEFAULT_STATS_INTERVAL_MS = 1000
        const val DEFAULT_INITIAL_BACKOFF_MS = 500L
        const val MAX_BACKOFF_MS = 15_000L
    }
}
