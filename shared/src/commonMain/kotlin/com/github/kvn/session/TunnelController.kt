package com.github.kvn.session

import co.touchlab.kermit.Logger
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.OutdatedHelperException
import com.github.kvn.engine.ResolverRefusal
import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.StartFailureException
import com.github.kvn.engine.VpnState
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

private val log = Logger.withTag("KVN/Tunnel")

/** Warnings held for a screen that is not collecting yet; one stop produces at most one. */
private const val WARNING_BUFFER = 8

/**
 * [TunnelController]'s generation and the state it belongs to, as one value,
 * so "bump and publish" and "publish only if still current" are single
 * compare-and-set steps on the flow itself — no lock. The desktop original
 * used a JVM monitor; a spin lock in common code was tried and is not
 * reentrant, and a `state` collector resuming inline (Unconfined,
 * `Main.immediate`) that reacts by calling `start` or `stop` would have
 * spun forever on its own thread.
 */
private data class Current(
    val generation: Long,
    val state: VpnState,
)

/** Publishes [state] and mints the generation that owns it, as one compare-and-set. */
private fun MutableStateFlow<Current>.newRequest(state: VpnState): Long =
    updateAndGet { Current(generation = it.generation + 1, state = state) }.generation

/**
 * The one [VpnController]: share link → [TunnelPlan] → [TunnelEngine], and
 * the state machine around it, for every platform.
 *
 * Grew up as the desktop controller over the privileged daemon and moved
 * here with its rules intact: a request generation under a lock so a slow
 * start or stop never clobbers a newer one; Error sticky until the next
 * explicit Connect; a session found running at construction adopted rather
 * than reported as off; an engine death after a requested stop not an
 * error. The engine behind it is the platform's — the daemon, the Android
 * service's in-process engine, the iOS Network Extension bridge — and gets
 * only [TunnelEngine.start], [TunnelEngine.stop] and its own events.
 *
 * Every change to the engine goes through here, in order, under one lock:
 * a start over a live session stops it first, and a network handover the
 * engine reports ([EngineEvent.NetworkChanged]) is a stop and a start on the
 * same plan, minted as a request like any other. An engine never rebuilds
 * a session on its own, so every event it emits is about the session this
 * controller last started, and no event needs to say which.
 */
class TunnelController(
    private val engine: TunnelEngine,
    private val sessionLog: SessionLog,
    private val scope: CoroutineScope,
) : VpnController {
    private val current = MutableStateFlow(Current(generation = 0, state = VpnState.Disconnected))

    /** [current]'s state alone; equal consecutive states are not re-emitted, as a `StateFlow` promises. */
    override val state: StateFlow<VpnState> = MappedStateFlow(current) { it.state }

    /**
     * The engine's warnings, passed on (see [TunnelEngine.warnings]).
     * Nothing here asks for a runtime permission — the platform's adapter
     * around this does, if it must.
     *
     * A channel, not a shared flow: a warning waits here until a screen takes
     * it. The main screen, which shows these, is out of composition while
     * Settings or Logs is open, and a shared flow with no subscriber drops
     * what it is given — a stop from the tray then would be logged and never
     * shown. Each warning is shown once; a full buffer drops the oldest.
     */
    private val _warnings = Channel<VpnWarning>(WARNING_BUFFER, BufferOverflow.DROP_OLDEST)
    override val warnings: Flow<VpnWarning> = _warnings.receiveAsFlow()

    private val _adopted = MutableStateFlow(false)

    /**
     * True while [state]'s Connected describes a session found already
     * running — the app relaunched over a tunnel — rather than one this
     * process started. The status indicator words its notification from it
     * ("already connected" against "connected"). Set before the adopted
     * Connected is published and cleared before [start] publishes
     * Connecting, so an observer always reads the flag that goes with the
     * state it sees; it cannot tell the two apart from the states alone,
     * since a conflated StateFlow may never show it the Connecting step.
     */
    val adopted: StateFlow<Boolean> = _adopted.asStateFlow()

    /**
     * Serialises [engine]'s `start`/`stop` calls so no implementation ever
     * sees them concurrently — see the contract on [TunnelEngine]. Without
     * this, a `stop()` fired right after `start()` on a multi-threaded
     * dispatcher can interleave with it — invisible in simulation, a leaked
     * subprocess or extension behind a real engine.
     */
    private val engineLock = Mutex()

    /**
     * The generation of the last request whose `engine.start()` succeeded —
     * not merely ran: a rejected start owns nothing, and the tunnel that may
     * have made the engine reject it still has to come down. Read and
     * written under [engineLock] only. A stop that reaches the lock after a
     * *newer* start has already brought the engine up must leave it running:
     * that stop was superseded, and stopping would take the new session down
     * while its stale generation keeps it from even publishing Disconnected —
     * Connecting or Connected shown over a stopped tunnel. Launch order is
     * request order except when a request is made from inside another's
     * publication (a `state` collector resumed inline that answers
     * Disconnecting with `start()`), which is exactly when this check decides.
     */
    private var lastStarted = 0L

    /**
     * The session the engine runs, from a successful `engine.start()` until
     * the stop that follows, or its death; null between sessions. It tells a
     * start that a session is live and must come down first, and gives a
     * network handover the request to rebuild from — the link and the DNS
     * choice, prepared again on the new network, as the old service did.
     * Under [engineLock] only, and cleared as soon as the session is down:
     * it carries the link's credentials.
     */
    private data class Live(
        val plan: TunnelPlan,
        val shareLink: String,
        val dns: DnsChoice,
    )

    private var live: Live? = null

    /**
     * Whether the engine has a session up that this controller must take
     * down before it starts another — its own ([live]), or one adopted at
     * construction, which has no request to rebuild from but is a tunnel all
     * the same. Under [engineLock] only; adoption sets it from the collector
     * that found the session, before any request can reach the lock.
     */
    @Volatile private var engineUp = false

    /**
     * The generation of the request last handed to `engine.start()` —
     * recorded just before the call, under [engineLock]. Read by [onEvent]
     * off the event collector: an engine's start can block past the next
     * request (the native start on Android), and the Running it emits when
     * it finally returns — or a death its session reports — belongs to the
     * request that called it, not to the one now Connecting and waiting for
     * the lock, which owns no session yet. So an event that arrives while
     * the current request has not been handed over is ignored; from the
     * hand-over on every event counts, including one during the call.
     */
    @Volatile private var handedToEngine = 0L

    // The request generation answers "is my queued request still the latest
    // one?" for a start() or stop() coroutine waiting on engineLock. A
    // state-based check (isStopping) cannot: by the time a queued coroutine
    // runs, the state may have moved on for reasons unrelated to whether a
    // *newer* request has since superseded it. start() and stop() each mint
    // a generation synchronously (before launching) with the state that goes
    // with it, capture it, and a queued coroutine compares its captured value
    // against the current one once it holds the lock — see newRequest and
    // publishIfCurrent, and the interleaving analysis on start and stop.

    init {
        // UNDISPATCHED so the subscription is live before the constructor
        // returns — an engine event emitted right after start() must not
        // race a collector that has not subscribed yet.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            engine.events.collect(::onEvent)
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            engine.warnings.collect { warning ->
                sessionLog.append("engine warning: $warning")
                _warnings.trySend(warning)
            }
        }

        // Ask the engine what it already has. A real engine's session can
        // outlive this process, so starting at Disconnected unconditionally
        // would show "off" over a live tunnel. A failure here is not an
        // error state: it means we could not ask, and Disconnected is the
        // honest thing to show until the user acts.
        scope.launch {
            val existing =
                runCatching { engine.currentState() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            if (existing != null && existing.running && current.value.state == VpnState.Disconnected) {
                sessionLog.append("adopted a session already running")
                engineUp = true
                _adopted.value = true
                val found =
                    VpnState.Connected(
                        uploadBytes = existing.uploadBytes,
                        downloadBytes = existing.downloadBytes,
                    )
                current.update { if (it.state == VpnState.Disconnected) it.copy(state = found) else it }
            }
        }
    }

    override fun start(
        shareLink: String,
        dns: DnsChoice,
    ) = start { StartTarget.Session(shareLink, dns) }

    /**
     * A start whose target is found when it runs: [load] reads it — the
     * Android service's start from the system reads the saved server —
     * inside this request, so a start or a stop issued while it loads
     * supersedes it like any later request. A [StartTarget.Refused], or a
     * load that throws, ends the request in Error.
     */
    fun start(load: suspend () -> StartTarget) {
        _adopted.value = false
        // Published and minted as one step, synchronously, before this
        // request's coroutine is even launched — see the note on the request
        // generation above and the interleaving analysis in connect().
        val myGeneration = current.newRequest(VpnState.Connecting)

        // Like prepare()'s failures: only while this is still the current request.
        fun fail(error: VpnState.Error) {
            if (!publishIfCurrent(myGeneration, error)) {
                sessionLog.append("start failure dropped — superseded by a later request: ${error.reason}")
            }
        }
        scope.launch {
            val target =
                runCatching { load() }.getOrElse { failure ->
                    if (failure is CancellationException) throw failure
                    log.e(failure) { "Failed to find what to start" }
                    fail(VpnState.Error("Failed to start: ${failure.message}", failure))
                    return@launch
                }
            when (target) {
                is StartTarget.Session -> connect(myGeneration, target.shareLink, target.dns, "Failed to start")
                is StartTarget.Refused -> {
                    sessionLog.append("start refused: ${target.failure.message()}")
                    fail(VpnState.Error(target.failure.message(), startFailure = target.failure))
                }
            }
        }
    }

    /**
     * A request's work after its Connecting is published: a live session
     * down, the plan prepared, the engine started — each step under the
     * lock with the generation checked, the lookup between them outside it.
     * [what] names the request in the Error a failure becomes.
     */
    private suspend fun connect(
        myGeneration: Long,
        shareLink: String,
        dns: DnsChoice,
        what: String,
    ) {
        // A session still up — a start issued without a stop before it,
        // which the UI never does but the controller allows, or the session
        // a network handover is rebuilding — comes down first, before the
        // lookup, so that a request that then fails to prepare leaves no
        // tunnel behind its Error. Under the lock, with the generation
        // checked, like every engine call.
        // Under the lock: whether this is still the latest request; a stale
        // one is logged as skipped.
        fun stillCurrent(): Boolean {
            val current = current.value.generation == myGeneration
            if (!current) sessionLog.append("start skipped — superseded by a later request")
            return current
        }
        val cleared = engineLock.withLock { stillCurrent() && (!engineUp || bringDown()) }
        if (!cleared) return
        // What the engine's host can do decides the config's shape, so it
        // is asked before anything is generated. An engine that cannot
        // say reports nothing, and nothing means "drop IPv6" — the shape
        // that promises no more than the routes deliver. The peer has a
        // say too (ServerConfig.supportsIpv6), which is why the link is
        // parsed before the resolver is judged.
        val carriesIpv6 = CAPABILITY_IPV6 in engine.capabilities()
        val plan = prepare(myGeneration, shareLink, dns, carriesIpv6, what) ?: return

        sessionLog.append(
            "start requested for ${plan.named}:${plan.config.port} (ipv6: ${plan.ipv6Note(carriesIpv6)})" +
                plan.homeNetworkNote?.let { ", $it" }.orEmpty(),
        )
        engineLock.withLock {
            // A stop() can be queued right behind this start() and win the
            // lock first, or land while this coroutine was merely waiting
            // for the lock. A state check (isStopping()) cannot tell "a
            // stop ran and finished, so I must not start" apart from "a
            // stop ran and finished, but a *newer* start (mine) is what
            // should own the outcome" — both land on Disconnected. Only
            // the generation counter answers the right question: is this
            // still the most recent request? If a stop (or another start)
            // was requested after this one, myGeneration is stale and the
            // engine must not be started — whichever request is current
            // owns starting or stopping it instead.
            if (!stillCurrent()) return@withLock
            // The plan reaches the engine here, after the generation
            // check, never earlier: a start that resumed late (a slow
            // capabilities() answer) must not hand the engine the old
            // request's config under a newer request's name.
            handedToEngine = myGeneration
            runCatching { engine.start(plan) }
                .onSuccess {
                    lastStarted = myGeneration
                    live = Live(plan, shareLink, dns)
                    engineUp = true
                }.onFailure { failure ->
                    if (failure is CancellationException) throw failure
                    // A start failure is the routine case for a real engine —
                    // a missing binary, a missing driver, an unapproved
                    // system extension — not an exceptional one. Mirrors
                    // prepare()'s parse-failure handling: both end in Error.
                    log.e(failure) { "Engine failed to start" }
                    sessionLog.append("engine failed to start: ${failure.message}")
                    publishIfCurrent(
                        myGeneration,
                        VpnState.Error(
                            "$what: ${failure.message}",
                            failure,
                            startFailure = (failure as? StartFailureException)?.failure,
                            outdatedHelper = (failure as? OutdatedHelperException)?.outdated,
                        ),
                    )
                }
        }
    }

    override fun stop() {
        if (current.value.state is VpnState.Disconnected) return
        // Published and minted as one step — see the note on the request
        // generation. A stop that completes slowly must not clobber a start
        // that was requested (and so bumped the generation) while it was in
        // flight.
        val myGeneration = current.newRequest(VpnState.Disconnecting)
        sessionLog.append("stop requested")
        scope.launch {
            engineLock.withLock {
                // engine.stop() runs whether or not this stop is still the
                // current request: the engine may genuinely be up from a
                // previous, now-superseded request, and it must come down.
                // The one exception is a start newer than this stop that has
                // already reached the engine — see lastStarted — whose
                // session this stop must not take down. Otherwise only the
                // *state write* is conditional: if a newer request has since
                // taken over, that request owns the state and this one must
                // not clobber it.
                if (lastStarted > myGeneration) {
                    sessionLog.append("stop skipped — a later start already owns the engine")
                    return@withLock
                }
                if (bringDown()) publishIfCurrent(myGeneration, VpnState.Disconnected)
            }
        }
    }

    /**
     * `engine.stop()` under the lock; true once the engine is confirmed down.
     *
     * The interface documents stop() as "returns once it is down" — a throw
     * breaks that promise, so we cannot claim Disconnected without lying.
     * Reporting Error (rather than silently landing on Disconnected) tells
     * the user a tunnel may still be up, which is the safer failure: a
     * wrongly-shown Disconnected could leave them thinking they are off the
     * VPN when they are not. Safety decision, not bookkeeping: a failed stop
     * leaves the engine's real state unknown, so the generation is bumped
     * again — past whatever a request queued behind this one captured — to
     * force that request to see itself as superseded and skip. Running the
     * engine's start() against an unconfirmed stop could double-start it or
     * race a still-live tunnel; the user has to take a fresh action (which
     * mints its own, later generation) to retry after seeing Error. An Error
     * already showing stays with the new generation — it is the one that
     * tells the user what to do.
     */
    private suspend fun bringDown(): Boolean {
        runCatching { engine.stop() }
            .onFailure { failure ->
                if (failure is CancellationException) throw failure
                log.e(failure) { "Engine failed to stop" }
                sessionLog.append("engine failed to stop: ${failure.message}")
                val error = unconfirmedStopError(failure)
                current.update { Current(it.generation + 1, it.state as? VpnState.Error ?: error) }
                return false
            }
        live = null
        engineUp = false
        return true
    }

    /**
     * The engine's host moved to another network and the session must be
     * rebuilt: a stop and a start from the same request — the link prepared
     * again, so the proxy is resolved on the new network, as the old
     * service did — as a request of its own: minted and published
     * (Connecting) like one, so a stop or a start the user issues meanwhile
     * supersedes it by generation exactly as it would any other. Only a
     * Connected session restarts; a handover reported while connecting,
     * stopping or in error changes nothing. A session this controller did
     * not start — one adopted at construction — has no request to rebuild
     * from and is left as it is.
     */
    private fun restart() {
        var myGeneration = 0L
        current.update {
            // Re-evaluated on every attempt of the compare-and-set: a retry
            // that finds the state no longer Connected must leave nothing
            // minted from the attempt before it.
            if (it.state is VpnState.Connected) {
                myGeneration = it.generation + 1
                Current(myGeneration, VpnState.Connecting)
            } else {
                myGeneration = 0L
                it
            }
        }
        if (myGeneration == 0L) return
        scope.launch {
            val request = engineLock.withLock { live }
            if (request == null) {
                sessionLog.append("network changed, but the session is not one this controller started — left as it is")
                publishIfCurrent(myGeneration, VpnState.Connected())
                return@launch
            }
            sessionLog.append("network changed — rebuilding the session")
            connect(myGeneration, request.shareLink, request.dns, "Failed to reconnect after a network change")
        }
    }

    companion object {
        /**
         * The Error for a stop the engine could not confirm — one text for
         * the controller and for a host's own shutdown path, so the user
         * reads the same warning wherever it comes from.
         */
        fun unconfirmedStopError(cause: Throwable? = null): VpnState.Error =
            VpnState.Error(
                buildString {
                    append("Failed to stop — the tunnel may still be running")
                    cause?.message?.let { append(": ").append(it) }
                },
                cause,
            )
    }

    /**
     * The [TunnelPlan] for the link: parsed, the resolver judged from the
     * parsed link alone (`refusedResolver`, no lookup), then resolved where
     * the engine wants the literal — before anything is generated and outside
     * the engine lock, since a lookup can take seconds and a queued stop must
     * not wait on it. Returns null on failure, after publishing the error
     * through [fail].
     */
    @Suppress("RedundantSuspendModifier") // false positive: TunnelPlan.resolved suspends inside runCatching
    private suspend fun prepare(
        generation: Long,
        shareLink: String,
        dns: DnsChoice,
        carriesIpv6: Boolean,
        what: String,
    ): TunnelPlan? {
        // A failure found before the lock — a refused resolver, an
        // unparseable link — is published only while the request is still
        // the current one. A start that resumed late, after a stop() or a
        // newer start() bumped the generation, must not write Error over
        // their state: Error is sticky, and it would make the newer
        // session's Running event ignored.
        fun fail(
            message: String,
            cause: Throwable? = null,
            refusal: ResolverRefusal? = null,
        ) {
            if (!publishIfCurrent(generation, VpnState.Error(message, cause, refusal))) {
                sessionLog.append("start failure dropped — superseded by a later request: $message")
            }
        }
        val parsed =
            runCatching { TunnelPlan.parse(shareLink) }
                .getOrElse { failure ->
                    log.e(failure) { "Failed to parse the share link" }
                    fail("$what: ${failure.message}", failure)
                    return null
                }
        val refusal = TunnelPlan.refusedResolver(parsed, dns, platformCarriesIpv6 = carriesIpv6)
        if (refusal != null) fail(refusal.message(), refusal = refusal)
        return if (refusal != null) {
            null
        } else {
            runCatching {
                if (engine.resolvesProxy) {
                    TunnelPlan.resolved(parsed, dns, platformCarriesIpv6 = carriesIpv6)
                } else {
                    TunnelPlan.of(parsed, dns, platformCarriesIpv6 = carriesIpv6)
                }
            }.getOrElse { failure ->
                if (failure is CancellationException) throw failure
                log.e(failure) { "Failed to prepare the tunnel" }
                fail("$what: ${failure.message}", failure)
                null
            }
        }
    }

    /**
     * Publishes [state] only while [generation] is still the current one, as
     * one compare-and-set, so no newer request can slip its own publication
     * in between the check and the write. Returns whether it was published,
     * which only a caller with something to undo or to report needs.
     */
    @IgnorableReturnValue
    private fun publishIfCurrent(
        generation: Long,
        state: VpnState,
    ): Boolean {
        var published = false
        current.update {
            published = it.generation == generation
            if (published) it.copy(state = state) else it
        }
        return published
    }

    private fun onEvent(event: EngineEvent) {
        when (event) {
            EngineEvent.Running -> {
                // Only a state of Connecting may become Connected here. First:
                // a Running event can land while stop()'s coroutine is still
                // awaiting engine.stop() — a requested disconnect must not be
                // flashed back to Connected. Second: Error is sticky
                // (VpnState.kt's contract) — a re-emitted Running (a flapping
                // real engine) must not overwrite it, and must not reset an
                // already-Connected state's traffic counters back to zero
                // either. start() sets Connecting synchronously before
                // engine.start() is even queued, and the generation guard
                // means only the current request's coroutine ever reaches
                // it, so Connecting is exactly the state a legitimate
                // Running arrives in — including a reconnect, since start()
                // sets Connecting again first.
                //
                // And only once this request has been handed to the engine
                // (handedToEngine): before that, a Running is a previous
                // start's, still returning from a blocked call.
                var connected = false
                var early = false
                current.update {
                    early = it.state == VpnState.Connecting && handedToEngine != it.generation
                    connected = it.state == VpnState.Connecting && !early
                    if (connected) it.copy(state = VpnState.Connected()) else it
                }
                if (connected) sessionLog.append("engine running — connected")
                if (early) sessionLog.append("engine running before the current request reached it — ignored")
            }
            is EngineEvent.Traffic ->
                current.update {
                    if (it.state is VpnState.Connected) {
                        it.copy(state = VpnState.Connected(event.uploadBytes, event.downloadBytes))
                    } else {
                        it
                    }
                }
            is EngineEvent.Died ->
                onEnded(VpnState.Error(event.reason ?: "The engine stopped unexpectedly"), sessionGone = true)
            EngineEvent.ContactLost -> {
                val lost = StartFailure.HELPER_LOST
                onEnded(VpnState.Error(lost.message(), startFailure = lost), sessionGone = false)
            }
            EngineEvent.NetworkChanged -> restart()
        }
    }

    /**
     * A death the user asked for is not an error, and never over an Error:
     * that is sticky (`VpnState`'s contract) and already names the cause — a
     * start that threw, whose session the engine then reports gone, must
     * not have its reason replaced by the generic one. Nor before the
     * current request was handed to the engine ([handedToEngine]): no
     * session of its exists to have died, so the death is a previous
     * session's, which the request is about to replace anyway. The check
     * and the write are one compare-and-set: a stop completing, or a newer
     * start publishing Connecting, between a separate check and the write
     * would have put this old session's Error over their state.
     *
     * [sessionGone] is false when the engine only lost sight of the session,
     * which may still be up. [engineUp] then stays set, so that the next start
     * stops that session first: the engine would refuse a second beside it.
     */
    private fun onEnded(
        error: VpnState.Error,
        sessionGone: Boolean,
    ) {
        var published = false
        current.update {
            val early = it.state == VpnState.Connecting && handedToEngine != it.generation
            published = !it.state.isStopping() && it.state !is VpnState.Error && !early
            if (published) it.copy(state = error) else it
        }
        if (published) sessionLog.append("${if (sessionGone) "engine died" else "engine lost"}: ${error.reason}")
        if (!sessionGone) return
        // The session is down, and with it goes the request it came from
        // and its credentials — unless a newer request has taken over
        // meanwhile, whose session this is not.
        scope.launch {
            engineLock.withLock {
                if (current.value.state is VpnState.Error) {
                    live = null
                    engineUp = false
                }
            }
        }
    }
}

/** True while a user-requested stop is in flight or has already landed. */
private fun VpnState.isStopping(): Boolean = this is VpnState.Disconnecting || this is VpnState.Disconnected

/**
 * [source] seen through [transform], as a `StateFlow`: the current value is
 * always the transform of the source's, and a collector gets it first and
 * then every change, equal consecutive values skipped as the contract asks.
 * Lets the controller keep one record as its source of truth and still
 * expose the plain state.
 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class MappedStateFlow<T, R>(
    private val source: StateFlow<T>,
    private val transform: (T) -> R,
) : StateFlow<R> {
    override val value: R get() = transform(source.value)

    override val replayCache: List<R> get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<R>): Nothing {
        var last: Any? = Unset
        source.collect { element ->
            val mapped = transform(element)
            if (last === Unset || last != mapped) {
                last = mapped
                collector.emit(mapped)
            }
        }
    }

    private object Unset
}
