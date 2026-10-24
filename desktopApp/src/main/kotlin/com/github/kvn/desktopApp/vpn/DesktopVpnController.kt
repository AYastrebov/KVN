package com.github.kvn.desktopApp.vpn

import co.touchlab.kermit.Logger
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.ShoesConfigGenerator
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.advertisedIps
import com.github.kvn.engine.parseShareLink
import com.github.kvn.engine.requirePortHoppingHasLiteralIp
import com.github.kvn.engine.resolveProxyHost
import com.github.kvn.engine.supportsIpv6
import com.github.kvn.engine.withResolvedHost
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import java.util.concurrent.atomic.AtomicLong

private val log = Logger.withTag("KVN/Desktop")

/**
 * Desktop [VpnController]: the real share-link → YAML → files pipeline, with
 * only the engine behind [DesktopEngine]. Mirrors `IosVpnController`'s
 * shape — the config is generated here and handed over as files, and an
 * engine death after a requested stop is not an error.
 *
 * `device_fd: 0` is a stand-in inherited from the mobile generator; a desktop
 * subprocess wants `device_name:`. That is the engine milestone's change to
 * `ShoesConfigGenerator`, not this class's.
 */
class DesktopVpnController(
    private val engine: DesktopEngine,
    private val paths: DesktopPaths,
    private val engineLog: EngineLog,
    private val scope: CoroutineScope,
) : VpnController {
    private val _state = MutableStateFlow<VpnState>(VpnState.Disconnected)
    override val state: StateFlow<VpnState> = _state.asStateFlow()

    /** Desktop has no runtime permissions to warn about — never emits. */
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
     * sees them concurrently — see the contract on [DesktopEngine]. Without
     * this, a `stop()` fired right after `start()` on a multi-threaded
     * dispatcher can interleave with it (observed with [SimulatedEngine]'s
     * non-`@Volatile` script field) — invisible in simulation, a leaked
     * subprocess or extension behind a real engine.
     */
    private val engineLock = Mutex()

    /**
     * Answers "is my queued request still the latest one?" for a `start()`
     * or `stop()` coroutine waiting on [engineLock]. A state-based check
     * ([isStopping]) cannot answer this: by the time a queued coroutine
     * runs, the state may have moved on for reasons unrelated to whether a
     * *newer* request has since superseded it. `start()` and `stop()` each
     * increment this synchronously (before launching), capture the value
     * they bumped it to, and a queued coroutine compares its captured value
     * against the current one once it holds the lock. See the interleaving
     * analysis on [start] and [stop].
     *
     * Bumped and compared only under [requests], together with the state
     * write that belongs to the step — see [newRequest] and [publishIfCurrent].
     */
    private val requestGeneration = AtomicLong(0)

    /**
     * Makes "bump the generation and publish the state that goes with it"
     * and "publish only if my generation is still current" single steps.
     * Without it, a request that checked its generation could publish Error
     * *after* a newer `start()` had already published Connecting and bumped,
     * and the newer session's Running would then be ignored (Error is
     * sticky). The sections are a field read and a write — never a suspend,
     * never engine I/O — so a plain monitor is right; [engineLock] stays the
     * lock for the engine calls.
     */
    private val requests = Any()

    init {
        // UNDISPATCHED so the subscription is live before the constructor
        // returns — an engine event emitted right after start() must not
        // race a collector that has not subscribed yet.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            engine.events.collect(::onEvent)
        }

        // Ask the engine what it already has. A real engine's session
        // outlives this process, so starting at Disconnected unconditionally
        // would show "off" over a live tunnel. A failure here is not an
        // error state: it means we could not ask, and Disconnected is the
        // honest thing to show until the user acts.
        scope.launch {
            val existing =
                runCatching { engine.currentState() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
            if (existing != null && existing.running && _state.value == VpnState.Disconnected) {
                engineLog.append("adopted a session already running")
                _adopted.value = true
                _state.value =
                    VpnState.Connected(
                        uploadBytes = existing.uploadBytes,
                        downloadBytes = existing.downloadBytes,
                    )
            }
        }
    }

    override fun start(
        shareLink: String,
        dns: DnsChoice,
    ) {
        _adopted.value = false
        // Published and minted as one step, synchronously, before this
        // request's coroutine is even launched — see requestGeneration's
        // kdoc and the interleaving analysis below.
        val myGeneration = newRequest(VpnState.Connecting)
        scope.launch {
            // What the daemon can do decides the config's shape, so it is
            // asked before anything is generated. An engine that cannot say
            // reports nothing, and nothing means "drop IPv6" — the shape that
            // promises no more than the routes deliver. The peer has a say
            // too (ServerConfig.supportsIpv6), which is why the link is
            // parsed before the resolver is judged.
            val daemonCarriesIpv6 = CAPABILITY_IPV6 in engine.capabilities()
            val prepared = prepare(myGeneration, shareLink, dns, daemonCarriesIpv6) ?: return@launch

            engineLog.append(
                "start requested for ${prepared.named}:${prepared.config.port} " +
                    "(ipv6: ${prepared.ipv6Note(daemonCarriesIpv6)})",
            )
            val session =
                SessionRequest(
                    excludeAddress = prepared.config.host,
                    dnsServers = dns.advertisedIps(),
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
                if (requestGeneration.get() != myGeneration) {
                    engineLog.append("start skipped — superseded by a later request")
                    return@withLock
                }
                runCatching {
                    // The YAML is written here, after the generation check and
                    // right before the engine reads it, never earlier: written
                    // from prepare(), a start that resumed late (a slow
                    // capabilities() answer) could overwrite the file a newer
                    // start had just produced, and the newer start — the one
                    // that passes this check — would then hand the engine the
                    // old request's YAML under its own exclusion and DNS.
                    // The file itself is for diagnosis: the daemon takes the
                    // YAML in the Start request, and this copy is what a user
                    // can paste into a bug report. It carries credentials, so
                    // the directory stays owner-only.
                    writeAtomically(paths.configYaml, prepared.yaml)
                    engine.start(paths, session)
                }.onFailure { failure ->
                    // A start failure is the routine case for a real engine — a
                    // missing binary, a missing driver, an unapproved system
                    // extension — not an exceptional one. Mirrors prepare()'s
                    // parse-failure handling: the iOS sibling keeps both under
                    // one try, this controller keeps both ending in Error.
                    log.e(failure) { "Engine failed to start" }
                    engineLog.append("engine failed to start: ${failure.message}")
                    publishIfCurrent(myGeneration, VpnState.Error("Failed to start: ${failure.message}", failure))
                }
            }
        }
    }

    override fun stop() {
        if (_state.value is VpnState.Disconnected) return
        // Published and minted as one step — see requestGeneration's kdoc. A
        // stop that completes slowly must not clobber a start that was
        // requested (and so bumped the generation) while it was in flight.
        val myGeneration = newRequest(VpnState.Disconnecting)
        engineLog.append("stop requested")
        scope.launch {
            engineLock.withLock {
                // engine.stop() always runs, regardless of generation: the
                // engine may genuinely be up from a previous, now-superseded
                // request, and it must come down. Only the *state write* is
                // conditional — if a newer request has since taken over, that
                // request owns _state and this one must not clobber it.
                runCatching { engine.stop() }
                    .onFailure { failure ->
                        // The interface documents stop() as "returns once it is
                        // down" — a throw breaks that promise, so we cannot claim
                        // Disconnected without lying. Reporting Error (rather than
                        // silently landing on Disconnected) tells the user a
                        // tunnel may still be up, which is the safer failure: a
                        // wrongly-shown Disconnected could leave them thinking
                        // they are off the VPN when they are not.
                        log.e(failure) { "Engine failed to stop" }
                        engineLog.append("engine failed to stop: ${failure.message}")
                        // Safety decision, not bookkeeping: a failed stop leaves
                        // the engine's real state unknown, so we bump the
                        // generation again — past whatever a start queued
                        // behind this stop captured — to force that queued
                        // start to see itself as superseded and skip. Running
                        // the engine's start() against an unconfirmed stop
                        // could double-start it or race a still-live tunnel;
                        // the user has to take a fresh action (which mints its
                        // own, later generation) to retry after seeing Error.
                        newRequest(
                            VpnState.Error(
                                "Failed to stop — the tunnel may still be running: ${failure.message}",
                                failure,
                            ),
                        )
                        return@withLock
                    }
                publishIfCurrent(myGeneration, VpnState.Disconnected)
            }
        }
    }

    /**
     * A request's config with the proxy already resolved to the literal the
     * daemon's host route will name, the YAML generated for it — request-local
     * until [start] writes it under the lock — and whether that YAML carries
     * IPv6: the daemon's offer and the peer's ability combined, as the
     * generator decides it. [named] is what the link said, for the log.
     */
    private class Prepared(
        val config: ServerConfig,
        val yaml: String,
        val carryIpv6: Boolean,
        private val originalHost: String,
    ) {
        val named: String
            get() = if (originalHost == config.host) config.host else "$originalHost (${config.host})"

        fun ipv6Note(daemonCarriesIpv6: Boolean): String =
            when {
                carryIpv6 -> "carried"
                daemonCarriesIpv6 -> "dropped: the peer has no IPv6 side"
                else -> "dropped by the daemon's routes"
            }
    }

    /**
     * Parses the link, resolves the proxy and generates the config, touching
     * no file: the YAML is written by [start] after the generation check, so
     * a superseded request never overwrites a newer one's.
     *
     * Resolved here, before anything is generated and outside the engine
     * lock (a lookup can take seconds, and a queued stop must not wait on
     * it): the YAML must name the literal the daemon's host route will
     * exclude. A hostname left in it made shoes resolve the name itself,
     * through a system resolver the daemon had just pointed into the tunnel,
     * and on a dual-stack name the v6 answer went into the tunnel being
     * brought up — the AmneziaWG peer never saw a handshake (2026-10-24).
     * `ServerConfig.withResolvedHost` keeps the hostname as SNI where TLS
     * needs it. Returns null on failure, after publishing the error through
     * [fail] — kept out of [start] to stay within detekt's `ReturnCount`.
     *
     * A v6 resolver is refused before the lookup, wherever v6 is not carried
     * — by the daemon's routes or by the peer: it would be advertised and
     * then unreachable while the session reports healthy. shoesd refuses it
     * too (for its own reason), but its error names the wire field, not the
     * setting the user should change. The decision needs only the parsed
     * link, so it does not wait on the network. Desktop-only by construction
     * — this controller is the desktop pipeline — so iOS keeps accepting v6
     * resolvers, which its extension advertises without a daemon in the way.
     */
    @Suppress("RedundantSuspendModifier") // false positive: resolveProxyHost suspends inside runCatching
    private suspend fun prepare(
        generation: Long,
        shareLink: String,
        dns: DnsChoice,
        daemonCarriesIpv6: Boolean,
    ): Prepared? {
        val parsed =
            runCatching { parseShareLink(shareLink).also(::requirePortHoppingHasLiteralIp) }
                .getOrElse { failure ->
                    log.e(failure) { "Failed to parse the share link" }
                    fail(generation, "Failed to start: ${failure.message}", failure)
                    return null
                }
        val carryIpv6 = daemonCarriesIpv6 && parsed.supportsIpv6()
        val refusal = refusedResolver(parsed, dns, carryIpv6)
        if (refusal != null) fail(generation, refusal)
        return if (refusal != null) {
            null
        } else {
            runCatching {
                val config = parsed.withResolvedHost(resolveProxyHost(parsed.host))
                val yaml = ShoesConfigGenerator.generate(config, tunFd = 0, dns = dns, carryIpv6 = carryIpv6)
                Prepared(config, yaml, carryIpv6, originalHost = parsed.host)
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
    ) {
        if (!publishIfCurrent(generation, VpnState.Error(message, cause))) {
            engineLog.append("start failure dropped — superseded by a later request: $message")
        }
    }

    /** Publishes [state] and mints the generation that owns it, as one step under [requests]. */
    private fun newRequest(state: VpnState): Long =
        synchronized(requests) {
            _state.value = state
            requestGeneration.incrementAndGet()
        }

    /**
     * Publishes [state] only while [generation] is still the current one,
     * under [requests], so no newer request can slip its own publication in
     * between the check and the write. Returns whether it was published.
     */
    private fun publishIfCurrent(
        generation: Long,
        state: VpnState,
    ): Boolean =
        synchronized(requests) {
            val current = requestGeneration.get() == generation
            if (current) _state.value = state
            current
        }

    private fun onEvent(event: EngineEvent) {
        when (event) {
            EngineEvent.Running -> {
                // Only a state of Connecting may become Connected here — this
                // subsumes the old isStopping() guard (Connecting already
                // excludes Disconnecting/Disconnected) and adds a second
                // reason for the same shape of check. First, the original
                // one: a Running event can land while stop()'s coroutine is
                // still awaiting engine.stop() — a requested disconnect must
                // not be flashed back to Connected. Second: Error is sticky
                // (VpnState.kt's contract) — a re-emitted Running (a flapping
                // real engine) must not overwrite it, and must not reset an
                // already-Connected state's traffic counters back to zero
                // either. start() sets Connecting synchronously before
                // engine.start() is even queued, and the generation guard
                // means only the current request's coroutine ever reaches
                // it, so Connecting is exactly the state a legitimate
                // Running arrives in — including a reconnect, since start()
                // sets Connecting again first.
                if (_state.value == VpnState.Connecting) {
                    engineLog.append("engine running — connected")
                    _state.value = VpnState.Connected()
                }
            }
            is EngineEvent.Traffic ->
                if (_state.value is VpnState.Connected) {
                    _state.value = VpnState.Connected(event.uploadBytes, event.downloadBytes)
                }
            is EngineEvent.Died -> onDied(event.reason)
        }
    }

    /** Mirrors iOS's `checkForError`: a death the user asked for is not an error. */
    private fun onDied(reason: String?) {
        if (isStopping()) return
        val message = reason ?: "The engine stopped unexpectedly"
        engineLog.append("engine died: $message")
        _state.value = VpnState.Error(message)
    }

    /** True while a user-requested stop is in flight or has already landed. */
    private fun isStopping(): Boolean {
        val current = _state.value
        return current is VpnState.Disconnecting || current is VpnState.Disconnected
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
            // target's name rather than resetting them, so this closes the
            // window where a world-readable file could briefly exist under
            // either name.
            restrictToOwner(tmp, isDirectory = false)
            SystemFileSystem.atomicMove(tmp, target)
        }.onFailure {
            SystemFileSystem.delete(tmp, mustExist = false)
            throw it
        }
    }
}

/**
 * The refusal for a v6 resolver that would be unreachable, or null when the
 * choice is fine: v6 is carried, or no v6 resolver was chosen. Decided from
 * the parsed link alone, before any lookup.
 */
private fun refusedResolver(
    config: ServerConfig,
    dns: DnsChoice,
    carryIpv6: Boolean,
): String? {
    val ipv6Resolver = dns.advertisedIps().firstOrNull { ':' in it }
    return if (carryIpv6 || ipv6Resolver == null) null else resolverRefusal(ipv6Resolver, config.supportsIpv6())
}

/** Why a v6 resolver is refused: the daemon's routes, or a peer that has no v6 side to reach it through. */
private fun resolverRefusal(
    ipv6Resolver: String,
    peerHasIpv6: Boolean,
): String =
    if (peerHasIpv6) {
        "The desktop tunnel cannot use an IPv6 DNS server ($ipv6Resolver) yet. Choose an IPv4 resolver in Settings."
    } else {
        "This tunnel has no IPv6 address, so an IPv6 DNS server ($ipv6Resolver) would be unreachable through it. " +
            "Choose an IPv4 resolver in Settings."
    }
