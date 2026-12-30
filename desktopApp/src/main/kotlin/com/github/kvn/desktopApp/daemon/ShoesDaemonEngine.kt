package com.github.kvn.desktopApp.daemon

import co.touchlab.kermit.Logger
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.restrictToOwner
import com.github.kvn.engine.OutdatedHelper
import com.github.kvn.engine.OutdatedHelperException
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
import kotlinx.coroutines.withTimeoutOrNull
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

/** How long a running session may go without an answer from the daemon before it is no longer shown as connected. */
private const val CONTACT_LOST_MS = 10_000L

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

/**
 * The oldest shoes that reads every config `ShoesConfigGenerator` writes.
 * shoes refuses a field it does not know, so this rises whenever the generator
 * starts to write something newer (`docs/build.md`, "Bumping shoes").
 */
internal const val MIN_ENGINE = "0.10.5"

/** What a `shoesd` built from a shoes checkout reports: no release, so nothing to compare. */
private const val UNVERSIONED_ENGINE = "0.0.0"
private val log = Logger.withTag("KVN/Desktop/Daemon")

/**
 * The [TunnelEngine] over the `shoesd` privileged daemon.
 *
 * Two of the daemon's four states map to no event: `STARTING` and `STOPPING`
 * are intervals the controller is already showing as Connecting and
 * Disconnecting, and re-announcing them would be noise. For the other two see
 * [handleStatus].
 *
 * The status watch starts with the engine, so that the end of a session found
 * running at launch is reported too. A [stop] ends it, and the next [start]
 * begins a new one (see [statusJob]).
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

    private var sawRunning = false

    /**
     * The status watch, a new one for each session, because no status says
     * which session it is about. The daemon reports every change before it
     * replies, so a stream opened after `Start` never tells of an earlier one.
     */
    private var statusJob: Job

    /**
     * The current session's stats collector — see [emitDied]'s KDoc for why
     * it does not outlive the session it was started for.
     *
     * Touched only from [start], [stop] and [emitDied], which never overlap:
     * [start]/[stop] are serialised against each other by `TunnelEngine`'s
     * contract, and both end the watch, and with it [emitDied], first.
     */
    private var sessionJob: Job? = null

    init {
        statusJob = scope.launch { watchStatusForever() }
    }

    override suspend fun start(plan: TunnelPlan) {
        statusJob.cancelAndJoin()
        sawRunning = false
        sessionJob?.cancelAndJoin()
        val yaml = plan.yaml()
        handshake()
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
        statusJob = scope.launch { watchStatusForever() }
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
    private suspend fun handshake() {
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
        refuseAnOldEngine(hello)
    }

    /**
     * An older daemon stays installed when the update offer is declined or the
     * update fails. It speaks the same protocol, but its shoes refuses this
     * KVN's config with a parser's message about an unknown field (WireGuard,
     * since 0.10), or accepts it and then breaks every dual-stack site
     * (`docs/shoes-upstream-issues.md` §13, before 0.9.3). One floor for every
     * session, checked before any config reaches the daemon, says what to do.
     *
     * A version that does not parse is not refused, nor is an unversioned
     * local build: the check is a guard for a known-old engine, not a reason
     * to strand an unknown one.
     */
    private fun refuseAnOldEngine(hello: HelloReply) {
        if (hello.engineVersion == UNVERSIONED_ENGINE) return
        if (isNewerVersion(MIN_ENGINE, hello.engineVersion) != true) return
        // Structured, so each surface words it in the user's language.
        throw OutdatedHelperException(OutdatedHelper(hello.engineVersion, MIN_ENGINE))
    }

    override suspend fun stop() {
        statusJob.cancelAndJoin()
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
     * Runs until a [stop] or the next [start]. A `WatchStatus` stream that ends
     * — by error or by graceful completion, both read the same way here — is
     * a connection failure per the design's "Error handling" section, not a
     * tunnel failure: this backs off and asks [DaemonClient.status] rather
     * than assuming the tunnel died. Only a `GetStatus` reply that says the
     * session is gone can turn into [EngineEvent.Died]. An unreachable daemon
     * means the next round tries again, forever; a session that was running
     * becomes [EngineEvent.ContactLost] on the way, see [reconnect].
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
     * changing the contract: this loop still never gives up.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun watchStatusForever() {
        var backoff = initialBackoffMs
        while (true) {
            var delivered = false
            try {
                client.watchStatus().collect { status ->
                    delivered = true
                    handleStatus(status)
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
     * A `STOPPED` seen here is a death, since our own [stop] ends the watch
     * first. The one exception is "requested" without a session seen running:
     * that is how an idle daemon reads.
     *
     * The reason is the sentence a user is shown, so a blank one or
     * "requested" becomes null, for the controller's fallback wording.
     */
    private suspend fun handleStatus(status: Status) {
        when (status.state) {
            StatusState.RUNNING -> {
                sawRunning = true
                _events.emit(EngineEvent.Running)
            }
            StatusState.STOPPED ->
                if (sawRunning || status.reason != REQUESTED) {
                    emitDied(status.reason.takeUnless { it.isBlank() || it == REQUESTED })
                }
            else -> Unit
        }
    }

    /**
     * Polls until the daemon answers, so that [watchStatusForever] can
     * resubscribe, and returns the delay the polling settled on so the caller
     * can carry it. A running session is given [CONTACT_LOST_MS] for that
     * answer: a daemon behind a local socket that stays silent for longer has
     * usually died, and its tunnel with it. The polling goes on after the loss.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun reconnect(initialBackoff: Long): Long {
        var backoff = initialBackoff

        suspend fun answer(): Status {
            while (true) {
                delay(backoff)
                try {
                    return client.status()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.d(e) { "GetStatus failed; asking again" }
                }
                backoff = nextBackoff(backoff)
            }
        }

        val status =
            withTimeoutOrNull(CONTACT_LOST_MS) { answer() } ?: run {
                if (sawRunning) {
                    sawRunning = false
                    log.w { "No answer from the daemon since the status stream dropped" }
                    _events.emit(EngineEvent.ContactLost)
                }
                answer()
            }
        handleStatus(status)
        return backoff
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
