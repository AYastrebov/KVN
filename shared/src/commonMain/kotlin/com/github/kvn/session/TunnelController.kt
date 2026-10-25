package com.github.kvn.session

import co.touchlab.kermit.Logger
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.ResolverRefusal
import com.github.kvn.engine.VpnState
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

private val log = Logger.withTag("KVN/Tunnel")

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
 */
class TunnelController(
    private val engine: TunnelEngine,
    private val sessionLog: SessionLog,
    private val scope: CoroutineScope,
) : VpnController {
    /**
     * The generation and the state it belongs to, as one value, so "bump
     * and publish" and "publish only if still current" are single
     * compare-and-set steps on the flow itself — no lock. The desktop
     * original used a JVM monitor; a spin lock in common code was tried and
     * is not reentrant, and a `state` collector resuming inline (Unconfined,
     * `Main.immediate`) that reacts by calling [start] or [stop] would have
     * spun forever on its own thread.
     */
    private data class Current(
        val generation: Long,
        val state: VpnState,
    )

    private val current = MutableStateFlow(Current(generation = 0, state = VpnState.Disconnected))

    /** [current]'s state alone; equal consecutive states are not re-emitted, as a `StateFlow` promises. */
    override val state: StateFlow<VpnState> = MappedStateFlow(current) { it.state }

    /** Nothing here asks for a runtime permission — the platform's adapter around this does, if it must. */
    override val warnings: SharedFlow<VpnWarning> = MutableSharedFlow<VpnWarning>().asSharedFlow()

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
     * The generation of the last request handed to `engine.start()` —
     * recorded just before the call, under [engineLock], success or not.
     * Read by [onDied] off the event collector: while the current request
     * has not been handed to the engine, no session of its exists to have
     * died, so a death then is an older session's — a restart that failed
     * while the replacement was still resolving its host, say — and must not
     * become the new request's sticky Error. Once the request is handed over
     * every death counts, including one during the call: an engine may
     * report a death between accepting a start and Running.
     */
    @Volatile private var handedToEngine = 0L

    /**
     * The plan handed over with [handedToEngine]; a death naming another plan
     * is an older session's. Cleared once the engine is confirmed down (or
     * the start failed): it carries the link's credentials, and must not
     * outlive the session it ran — a reference the old desktop and Android
     * code dropped on purpose.
     */
    @Volatile private var handedPlan: TunnelPlan? = null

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
    ) {
        _adopted.value = false
        // Published and minted as one step, synchronously, before this
        // request's coroutine is even launched — see the note on the request
        // generation above and the interleaving analysis below.
        val myGeneration = newRequest(VpnState.Connecting)
        scope.launch {
            // What the engine's host can do decides the config's shape, so it
            // is asked before anything is generated. An engine that cannot
            // say reports nothing, and nothing means "drop IPv6" — the shape
            // that promises no more than the routes deliver. The peer has a
            // say too (ServerConfig.supportsIpv6), which is why the link is
            // parsed before the resolver is judged.
            val carriesIpv6 = CAPABILITY_IPV6 in engine.capabilities()
            val plan = prepare(myGeneration, shareLink, dns, carriesIpv6) ?: return@launch

            sessionLog.append(
                "start requested for ${plan.named}:${plan.config.port} (ipv6: ${plan.ipv6Note(carriesIpv6)})",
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
                if (current.value.generation != myGeneration) {
                    sessionLog.append("start skipped — superseded by a later request")
                    return@withLock
                }
                // The plan reaches the engine here, after the generation
                // check, never earlier: a start that resumed late (a slow
                // capabilities() answer) must not hand the engine the old
                // request's config under a newer request's name.
                handedPlan = plan
                handedToEngine = myGeneration
                runCatching { engine.start(plan) }
                    .onSuccess { lastStarted = myGeneration }
                    .onFailure { failure ->
                        if (failure is CancellationException) throw failure
                        handedPlan = null
                        // A start failure is the routine case for a real engine — a
                        // missing binary, a missing driver, an unapproved system
                        // extension — not an exceptional one. Mirrors prepare()'s
                        // parse-failure handling: both end in Error.
                        log.e(failure) { "Engine failed to start" }
                        sessionLog.append("engine failed to start: ${failure.message}")
                        publishIfCurrent(myGeneration, VpnState.Error("Failed to start: ${failure.message}", failure))
                    }
            }
        }
    }

    override fun stop() {
        if (current.value.state is VpnState.Disconnected) return
        // Published and minted as one step — see the note on the request
        // generation. A stop that completes slowly must not clobber a start
        // that was requested (and so bumped the generation) while it was in
        // flight.
        val myGeneration = newRequest(VpnState.Disconnecting)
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
                runCatching { engine.stop() }
                    .onFailure { failure ->
                        if (failure is CancellationException) throw failure
                        // The interface documents stop() as "returns once it is
                        // down" — a throw breaks that promise, so we cannot claim
                        // Disconnected without lying. Reporting Error (rather than
                        // silently landing on Disconnected) tells the user a
                        // tunnel may still be up, which is the safer failure: a
                        // wrongly-shown Disconnected could leave them thinking
                        // they are off the VPN when they are not.
                        // Safety decision, not bookkeeping: a failed stop leaves
                        // the engine's real state unknown, so we bump the
                        // generation again — past whatever a start queued
                        // behind this stop captured — to force that queued
                        // start to see itself as superseded and skip. Running
                        // the engine's start() against an unconfirmed stop
                        // could double-start it or race a still-live tunnel;
                        // the user has to take a fresh action (which mints its
                        // own, later generation) to retry after seeing Error.
                        newRequest(unconfirmedStop(failure))
                        return@withLock
                    }
                // Down: the plan it ran on is not needed any more, and it
                // carries the link's credentials.
                handedPlan = null
                publishIfCurrent(myGeneration, VpnState.Disconnected)
            }
        }
    }

    /**
     * For a host whose service must not end while its engine is up — the
     * Android `VpnService` keeps its system binding while its TUN is
     * established, so a service that stops itself over a live engine never
     * reaches `onDestroy`. With the state terminal (Disconnected or Error),
     * confirms the engine is down: [Settlement.DOWN]. [Settlement.MOVED_ON]
     * when a newer request has moved the state on; the engine is then left
     * alone, since that request owns it. Decided under the engine lock: a
     * newer start publishes its Connecting synchronously before its
     * coroutine can reach the lock, so what the lock finds is decisive, and
     * no stop here can land on a session a later start brought up.
     *
     * Normally the stop is a no-op. It is for a start that failed in
     * preparation over a live session — reported as Error without touching
     * the engine — and for a stop the engine could not confirm, which takes
     * the same safety path as [stop]'s failure and is
     * [Settlement.UNCONFIRMED]: not to be retried, the engine having said all
     * it can. The generation advances either way, so a start queued behind
     * the stop sees itself superseded and does not run against an engine of
     * unknown state — [stop]'s rule. What is published with it: an Error
     * already showing stays — Error is sticky, and the message the user has
     * is the one that tells them what to do ("restart the app", say), which
     * the generic one would replace — and anything else becomes the
     * unconfirmed-stop Error.
     */
    suspend fun settleEngine(): Settlement =
        engineLock.withLock {
            val state = current.value.state
            if (state !is VpnState.Disconnected && state !is VpnState.Error) return@withLock Settlement.MOVED_ON
            runCatching { engine.stop() }
                .onFailure { failure ->
                    // A cancelled caller — the service being destroyed — is
                    // not a failed stop: turned into Error and false, it would
                    // have a cancelled mirror retrying forever.
                    if (failure is CancellationException) throw failure
                    val error = unconfirmedStop(failure)
                    current.update { Current(it.generation + 1, it.state as? VpnState.Error ?: error) }
                    return@withLock Settlement.UNCONFIRMED
                }
            handedPlan = null
            Settlement.DOWN
        }

    /** Logs a stop the engine could not confirm and builds its Error — the one place both failure paths share. */
    private fun unconfirmedStop(failure: Throwable): VpnState.Error {
        log.e(failure) { "Engine failed to stop" }
        sessionLog.append("engine failed to stop: ${failure.message}")
        return unconfirmedStopError(failure)
    }

    companion object {
        /**
         * The Error for a stop the engine could not confirm — one text for
         * the controller's two paths and for a host's own shutdown path, so
         * the user reads the same warning wherever it comes from.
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

    /** What [settleEngine] found. */
    enum class Settlement {
        /** The state is terminal and the engine confirmed it is down. */
        DOWN,

        /** A newer request has moved the state on; the engine is its. */
        MOVED_ON,

        /** The engine could not confirm it is down; the state is now the Error that says so. */
        UNCONFIRMED,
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
    ): TunnelPlan? {
        val parsed =
            runCatching { TunnelPlan.parse(shareLink) }
                .getOrElse { failure ->
                    log.e(failure) { "Failed to parse the share link" }
                    fail(generation, "Failed to start: ${failure.message}", failure)
                    return null
                }
        val refusal = TunnelPlan.refusedResolver(parsed, dns, platformCarriesIpv6 = carriesIpv6)
        if (refusal != null) fail(generation, refusal.message(), refusal = refusal)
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
                fail(generation, "Failed to start: ${failure.message}", failure)
                null
            }
        }
    }

    /**
     * Publishes a start failure found before the lock — a refused resolver,
     * an unparseable link — but only while the request is still the current
     * one. A start that resumed late, after a stop() or a newer start()
     * bumped the generation, must not write Error over their state: Error is
     * sticky, and it would make the newer session's Running event ignored.
     */
    private fun fail(
        generation: Long,
        message: String,
        cause: Throwable? = null,
        refusal: ResolverRefusal? = null,
    ) {
        if (!publishIfCurrent(generation, VpnState.Error(message, cause, refusal))) {
            sessionLog.append("start failure dropped — superseded by a later request: $message")
        }
    }

    /** Publishes [state] and mints the generation that owns it, as one compare-and-set. */
    private fun newRequest(state: VpnState): Long =
        current.updateAndGet { Current(generation = it.generation + 1, state = state) }.generation

    /**
     * Publishes [state] only while [generation] is still the current one, as
     * one compare-and-set, so no newer request can slip its own publication
     * in between the check and the write. Returns whether it was published.
     */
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
            is EngineEvent.Running -> {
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
                // And only the current request's tunnel: a Running that
                // arrives before the current request was handed to the engine
                // (handedToEngine behind its generation), or that names
                // another session than the one handed over (event.of), is a
                // superseded start's — an engine whose native start blocks
                // past the controller's next request — and must not mark a
                // request Connected that has no tunnel yet. Decided inside the
                // one compare-and-set with the state, as for a death.
                var connected = false
                var stale = false
                current.update {
                    stale = (it.state == VpnState.Connecting && handedToEngine != it.generation) ||
                        (event.of != null && event.of !== handedPlan)
                    connected = it.state == VpnState.Connecting && !stale
                    if (connected) it.copy(state = VpnState.Connected()) else it
                }
                if (connected) sessionLog.append("engine running — connected")
                if (stale) sessionLog.append("engine running, but not the current request's session — ignored")
            }
            is EngineEvent.Traffic ->
                current.update {
                    if (it.state is VpnState.Connected) {
                        it.copy(state = VpnState.Connected(event.uploadBytes, event.downloadBytes))
                    } else {
                        it
                    }
                }
            is EngineEvent.Died -> onDied(event.reason, event.of)
        }
    }

    /**
     * A death the user asked for is not an error, and neither is one that
     * arrives before the current request was handed to the engine — see
     * [handedToEngine]; nor one that names a plan other than the one handed
     * over ([EngineEvent.Died.of]) — an engine's own restart failing for a
     * session this controller has already replaced, however late the event
     * is consumed. From the hand-over on, an unnamed death during Connecting
     * is this session's and counts. Never over an Error: that is sticky
     * (`VpnState`'s contract) and already names the cause — a start that
     * threw, whose session the engine then reports gone, must not have its
     * reason replaced by the generic one. The check and the write are one
     * compare-and-set: a stop completing, or a newer start publishing
     * Connecting, between a separate check and the write would have put
     * this old session's Error over their state.
     */
    private fun onDied(
        reason: String?,
        of: TunnelPlan?,
    ) {
        val message = reason ?: "The engine stopped unexpectedly"
        var published = false
        var stale = false
        current.update {
            stale = (it.state == VpnState.Connecting && handedToEngine != it.generation) ||
                (of != null && of !== handedPlan)
            published = !it.state.isStopping() && it.state !is VpnState.Error && !stale
            if (published) it.copy(state = VpnState.Error(message)) else it
        }
        if (published) sessionLog.append("engine died: $message")
        if (stale) sessionLog.append("engine died, but not the current request's session — an older session's")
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
