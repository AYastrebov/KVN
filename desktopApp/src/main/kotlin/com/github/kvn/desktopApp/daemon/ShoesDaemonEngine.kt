package com.github.kvn.desktopApp.daemon

import co.touchlab.kermit.Logger
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.restrictToOwner
import com.github.kvn.session.CAPABILITY_IPV6
import com.github.kvn.session.EngineEvent
import com.github.kvn.session.EngineState
import com.github.kvn.session.TunnelEngine
import com.github.kvn.session.TunnelPlan
import com.github.kvn.vpn.VpnWarning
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
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import shoes.daemon.v1.HelloReply
import shoes.daemon.v1.Status
import shoes.daemon.v1.StatusState
import shoes.daemon.v1.StopReplyOutcome

private const val EVENT_BUFFER = 16
private const val REQUESTED = "requested"
private const val BACKOFF_MULTIPLIER = 2
private const val MAX_BACKOFF_MS = 15_000L

/**
 * Doubling, capped. The one place the growth rule lives.
 *
 * Top-level rather than a method because it is pure and because
 * [ShoesDaemonEngine] is at detekt's function ceiling — a private function
 * with no reason to be a member is the honest one to move out.
 */
private fun nextBackoff(current: Long): Long = (current * BACKOFF_MULTIPLIER).coerceAtMost(MAX_BACKOFF_MS)

/**
 * The wire contract this client was written against.
 *
 * `daemon.proto` says it outright: fields are added, never renumbered or
 * repurposed, and `HelloReply.protocol` is what a client checks before it
 * trusts anything else. A daemon answering anything but this is a daemon whose
 * `StartRequest` fields may not mean what this build thinks they mean — which,
 * for a message carrying routing and DNS instructions to a root process, is
 * not a thing to find out by trying.
 */
internal const val PROTOCOL_VERSION = 1

/** The first shoes that resets a SYN its rules block by address (`docs/shoes-upstream-issues.md` §13). */
internal const val MIN_ENGINE_FOR_DROPPED_IPV6 = "0.9.3"
private val log = Logger.withTag("KVN/Desktop/Daemon")

/**
 * The [TunnelEngine] over the `shoesd` privileged daemon.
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
@Suppress("TooManyFunctions") // the seam's methods plus the status watch; splitting the watch out is its own change
class ShoesDaemonEngine(
    private val client: DaemonClient,
    private val scope: CoroutineScope,
    /** Where the diagnostic copy of each session's config goes. */
    private val paths: DesktopPaths,
    private val statsIntervalMs: Int = DEFAULT_STATS_INTERVAL_MS,
    private val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
) : TunnelEngine {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = EVENT_BUFFER)
    override val events: Flow<EngineEvent> = _events.asSharedFlow()

    /** The daemon's non-fatal answers; today only a stop that did not confirm the device's release. */
    private val _warnings = MutableSharedFlow<VpnWarning>(extraBufferCapacity = EVENT_BUFFER)
    override val warnings: Flow<VpnWarning> = _warnings.asSharedFlow()

    /**
     * The daemon excludes the literal the controller resolved from the
     * tunnel; a hostname here would be looked up through the tunnel itself.
     */
    override val resolvesProxy: Boolean = true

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
     * serialised against each other by `TunnelEngine`'s contract (the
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

    override suspend fun start(plan: TunnelPlan) {
        stopRequested = false
        sessionJob?.cancelAndJoin()
        val yaml = plan.yaml()
        handshake(plan)
        // A copy for diagnosis: the daemon takes the YAML in the Start
        // request, and this file is what a user can paste into a bug report —
        // the only thing that makes a rejected config readable after the
        // fact. Written right here, under the controller's lock and after its
        // generation check, so a superseded start never overwrites a newer
        // one's; after the handshake, so an absent or incompatible daemon
        // leaves no credential-bearing file behind; and best-effort, since a
        // full disk must not stop a tunnel the daemon would accept. It
        // carries credentials, so it is owner-only.
        runCatching { writeAtomically(paths.configYaml, yaml) }
            .onFailure { log.w(it) { "could not keep the diagnostic copy of the config" } }
        client.start(
            yaml = yaml,
            exclude = listOf(plan.excludeAddress),
            dns = plan.dnsServers,
        )
        sessionJob = scope.launch { watchStats() }
    }

    private fun writeAtomically(
        target: Path,
        text: String,
    ) {
        val tmp = Path(target.parent ?: paths.root, "${target.name}.tmp")
        runCatching {
            SystemFileSystem.sink(tmp, append = false).buffered().use { it.writeString(text) }
            // Restricted before the rename, not after: atomicMove is a
            // rename, which carries the tmp file's permission bits over to
            // target's name rather than resetting them.
            restrictToOwner(tmp, isDirectory = false)
            SystemFileSystem.atomicMove(tmp, target)
        }.onFailure {
            SystemFileSystem.delete(tmp, mustExist = false)
            throw it
        }
    }

    /**
     * `Hello`, before every `Start`, for two reasons that happen to want the
     * same call.
     *
     * The protocol check is the stated one: `daemon.proto` reserves
     * `HelloReply.protocol` as the thing a client verifies before trusting
     * any other field, and a `StartRequest` is the message where being wrong
     * about field meanings costs the most. Nothing else in this class asked
     * the daemon what it was.
     *
     * The second reason is [DaemonClient.start]'s re-kinding of UNAVAILABLE,
     * which reads a `Start` failure as "routes or DNS could not be applied"
     * rather than "the daemon is unreachable". That reading is only sound if
     * the transport has already answered once — otherwise a stale socket left
     * by a dead daemon reports a routing problem. This call is what makes it
     * sound; do not remove it without also removing that.
     */
    private suspend fun handshake(plan: TunnelPlan) {
        val hello = client.hello()
        if (hello.protocol != PROTOCOL_VERSION) {
            throw DaemonFailure(
                DaemonFailure.Kind.INTERNAL,
                "The VPN helper speaks daemon protocol ${hello.protocol}, but this KVN speaks " +
                    "$PROTOCOL_VERSION. Update whichever is older — the helper is shoesd " +
                    "${hello.daemonVersion.ifBlank { "(unknown version)" }}.",
            )
        }
        log.i {
            "shoesd ${hello.daemonVersion} (shoes ${hello.engineVersion}), " +
                "protocol ${hello.protocol}, capabilities ${hello.capabilitiesList}"
        }
        refuseDroppedIpv6OnAnOldEngine(hello, plan)
    }

    /**
     * A daemon with the `ipv6` capability routes v6 into the tunnel for every
     * session; nothing in `Start` turns that off. A session that drops v6
     * (a proxy, SSTP, OpenConnect, a WireGuard peer with no v6 side) then
     * relies on the engine to refuse a blocked connection at its SYN, so the
     * app falls back to v4 at once. shoes before [MIN_ENGINE_FOR_DROPPED_IPV6]
     * accepted the connection first and then closed it, which a browser reads
     * as a reset to give up on, not a failure to fall back from: every
     * dual-stack site fails (`docs/shoes-upstream-issues.md` §13). Such an
     * engine stays installed when the update offer is declined, so the start
     * is refused here, before any config reaches it, with the way out named.
     *
     * A version that does not parse is not refused: the check is a guard for
     * a known-old engine, not a reason to strand an unknown one.
     */
    private fun refuseDroppedIpv6OnAnOldEngine(
        hello: HelloReply,
        plan: TunnelPlan,
    ) {
        val routesIpv6In = CAPABILITY_IPV6 in hello.capabilitiesList
        if (!routesIpv6In || plan.carryIpv6) return
        if (isNewerVersion(MIN_ENGINE_FOR_DROPPED_IPV6, hello.engineVersion) != true) return
        throw DaemonFailure(
            DaemonFailure.Kind.INTERNAL,
            "The VPN helper runs shoes ${hello.engineVersion}, which routes IPv6 into the tunnel but cannot " +
                "refuse it cleanly for this server, so every site with an IPv6 address would fail to load. " +
                "Update the helper to shoes $MIN_ENGINE_FOR_DROPPED_IPV6 or later: restart KVN and accept " +
                "its offer to update the helper, or reinstall KVN.",
        )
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
        // TIMED_OUT is a successful stop: the daemon put routes and DNS back
        // and keeps its revert record for the next start to finish with
        // (shoes' supervisor, `revert`). Only the device's release is
        // unconfirmed, so this is Disconnected with a warning, not a throw —
        // a throw reads as "the tunnel may still be up", which for traffic
        // it is not, and would hold Quit and Remove behind an Error.
        if (client.stop() == StopReplyOutcome.TIMED_OUT) {
            log.w { "The daemon stopped the session but did not confirm it released the tunnel device" }
            _warnings.tryEmit(VpnWarning.DeviceReleaseUnconfirmed)
        }
    }

    /**
     * A fresh `Hello` every time, never a remembered one. The daemon behind
     * the socket can change while this process runs — a package upgrade
     * replaces it, the reconnect loop finds a new one — and a reply cached
     * from the old daemon would keep an upgraded one's capabilities hidden
     * until the app restarts (a custom IPv6 resolver refused for good, for
     * one). The cost is one local round trip per start.
     *
     * A daemon that does not answer yields an empty set: "nothing" makes
     * the controller generate the shape that promises least, which is the
     * right default for one call — and the usual reason it did not answer is
     * that it was restarting, so the next call asks again.
     */
    override suspend fun capabilities(): Set<String> {
        val hello: HelloReply? =
            runCatching { client.hello() }
                .onFailure {
                    if (it is CancellationException) throw it
                    log.w(it) { "Could not ask the daemon what it can do" }
                }.getOrNull()
        return hello?.capabilitiesList.orEmpty().toSet()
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
     *
     * The backoff is reset by a subscription that *delivered* a status, not
     * by one that was merely established. Those differ, and the difference is
     * a battery: if `WatchStatus` is rejected the instant it opens — a
     * permission change, a daemon that answers `GetStatus` and refuses
     * streams — while `GetStatus` keeps answering, [reconnect] returns
     * immediately every round and nothing here would ever escalate. That is a
     * resubscribe every [initialBackoffMs] forever, with a warning logged
     * each time, on a laptop. Carrying the backoff across consecutive fruitless
     * cycles turns it into one every [MAX_BACKOFF_MS] instead, without
     * changing the contract: this loop still never gives up and still never
     * reports [EngineEvent.Died] for unreachability alone.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun watchStatusForever() {
        var backoff = initialBackoffMs
        while (true) {
            var delivered = false
            try {
                client.watchStatus().collect { status ->
                    delivered = true
                    handleLiveStatus(status)
                }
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
            backoff = if (delivered) initialBackoffMs else nextBackoff(backoff)
            backoff = reconnect(backoff)
        }
    }

    /**
     * In-stream mapping: unconditional, exactly what a live status says right
     * now.
     *
     * `STOPPED` splits on one question only — did *this* client ask for it?
     * "requested" says yes and is not a death; anything else, including a
     * blank reason, is. A blank reason is a daemon that stopped without
     * saying why, not a daemon that did not stop: swallowing it left the UI
     * showing Connected over a tunnel carrying nothing, with no event ever
     * arriving to correct it. [handleGoneStatus] has always read a blank
     * reason this way — as `Died(null)`, the generic "stopped unexpectedly" —
     * and the two paths describe the same daemon.
     *
     * `Died(null)` rather than `Died("")`: the reason is the sentence a user
     * is shown, and an empty one would replace the controller's fallback
     * wording with nothing at all.
     */
    private suspend fun handleLiveStatus(status: Status) {
        when (status.state) {
            StatusState.RUNNING -> {
                sawRunning = true
                _events.emit(EngineEvent.Running)
            }
            StatusState.STOPPED -> {
                if (status.reason == REQUESTED) {
                    sawRunning = false
                } else {
                    emitDied(status.reason.ifBlank { null })
                }
            }
            else -> Unit
        }
    }

    /**
     * Polls [DaemonClient.status] with exponential backoff (doubling from
     * [initialBackoff], capped at [MAX_BACKOFF_MS]) until it can resubscribe,
     * and returns the delay it settled on so the caller can carry it. The
     * reset lives in [watchStatusForever] instead, where the one fact that
     * justifies it is known: whether the last subscription actually delivered
     * a status. Returning [initialBackoffMs] unconditionally from here — as
     * this did — meant a stream that failed instantly, round after round,
     * never escalated at all.
     *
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
                    backoff = nextBackoff(backoff)
                    continue
                }
            if (status.state == StatusState.STOPPED) {
                handleGoneStatus(status)
            }
            return backoff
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
    }
}
