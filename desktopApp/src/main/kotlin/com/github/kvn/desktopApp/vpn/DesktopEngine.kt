package com.github.kvn.desktopApp.vpn

import kotlinx.coroutines.flow.Flow

/**
 * What the desktop controller needs from an engine, and nothing else.
 *
 * A shoes subprocess (Linux, Windows) reports readiness by a log line and
 * death by its exit code; a macOS Network Extension by `NEVPNStatus` and an
 * error file. Both reduce to the three [EngineEvent]s, so this is the seam a
 * real engine lands behind. [SimulatedEngine] is the only implementation
 * today.
 *
 * `DesktopVpnController` serialises [start] and [stop] behind a `Mutex` — it
 * never calls one while the other is in flight. An implementation may
 * therefore assume it is never entered concurrently and need not add its own
 * locking. Both methods may throw; the controller is responsible for turning
 * that into a state the UI can show, not the engine.
 */
interface DesktopEngine {
    /** Hot; emits until [stop] or an unrequested exit. */
    val events: Flow<EngineEvent>

    /**
     * Starts the engine on the files at [paths] and returns once the request
     * is accepted — not once the tunnel is up. [EngineEvent.Running] says that.
     *
     * May throw — a missing binary, a missing driver, an unapproved system
     * extension are all routine failure modes for a real engine, not
     * exceptional ones. The caller surfaces the failure; this call does not
     * need to.
     */
    suspend fun start(
        paths: DesktopPaths,
        session: SessionRequest,
    )

    /**
     * Stops the engine. Idempotent; returns once it is down.
     *
     * May throw if it cannot confirm the tunnel is down — the caller must
     * treat that as "state unknown", not as "stopped".
     */
    suspend fun stop()

    /**
     * What the engine already knows about a session, or null when it cannot
     * say.
     *
     * Exists because a real engine outlives this process: the daemon owns the
     * tunnel, so a relaunched app must ask rather than assume it starts
     * disconnected. An engine with no such notion returns null and the
     * controller stays [com.github.kvn.engine.VpnState.Disconnected].
     */
    suspend fun currentState(): EngineState? = null

    /**
     * What the engine's host can do, as the daemon reports it in `Hello` —
     * `routes`, `dns`, `ipv6` (see [CAPABILITY_IPV6]). Read before the config
     * is generated, because the config's shape depends on it. Empty when the
     * engine cannot say, which the controller treats as "assume nothing":
     * the simulated engine reports what it was told, a daemon that is not
     * answering reports nothing and is asked again next time.
     */
    suspend fun capabilities(): Set<String> = emptySet()
}

sealed interface EngineEvent {
    /**
     * The tunnel is up. Exists because shoes' control API has no Starting
     * state and a GUI that shows Connected at `start()` is lying.
     */
    data object Running : EngineEvent

    /** Cumulative counters since [Running]. */
    data class Traffic(
        val uploadBytes: Long,
        val downloadBytes: Long,
    ) : EngineEvent

    /** Ended without [DesktopEngine.stop]; [reason] is the engine's message, or null. */
    data class Died(
        val reason: String?,
    ) : EngineEvent
}

/**
 * A session the engine already has, as seen at construction.
 *
 * Deliberately not an [EngineEvent]: events describe transitions this
 * process witnessed, and adopting a session is neither a transition nor
 * something we saw happen.
 */
data class EngineState(
    val running: Boolean,
    val uploadBytes: Long,
    val downloadBytes: Long,
)

/**
 * What a session needs that the config document cannot carry.
 *
 * [excludeAddress] is the proxy server's literal IPv4 address, resolved by
 * the controller. The daemon installs a host route for it via the pre-tunnel
 * gateway; without that, the proxy's own connection routes into the tunnel
 * it is carrying. IPv4 only — the daemon refuses v6 here, because it rejects
 * `::/1` and `8000::/1` for the life of a session.
 *
 * [dnsServers] are advertised to the host as the tunnel's resolvers.
 */
data class SessionRequest(
    val excludeAddress: String,
    val dnsServers: List<String>,
)
