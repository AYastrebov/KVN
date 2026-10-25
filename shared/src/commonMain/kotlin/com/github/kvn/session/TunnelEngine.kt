package com.github.kvn.session

import kotlinx.coroutines.flow.Flow

/**
 * What [TunnelController] needs from a platform's engine, and nothing else.
 *
 * A privileged daemon reports readiness over a status stream and death by
 * a stop reason; a Network Extension by `NEVPNStatus` and an error file; an
 * in-process JNI engine by its callbacks. All reduce to the three
 * [EngineEvent]s, so this is the seam each platform's integration lands
 * behind, and the one state machine drives all of them.
 *
 * The controller serialises [start] and [stop] behind a lock — it never
 * calls one while the other is in flight. An implementation may therefore
 * assume it is never entered concurrently and need not add its own locking.
 * Both methods may throw; the controller turns that into a state the UI can
 * show, not the engine.
 */
interface TunnelEngine {
    /** Hot; emits until [stop] or an unrequested exit. */
    val events: Flow<EngineEvent>

    /**
     * Whether the controller resolves the proxy to a literal before handing
     * the plan over (`TunnelPlan.resolved`) — the daemon and the Android
     * service need the literal they exclude from the tunnel — or leaves the
     * host as named for an engine that resolves it itself, like the iOS
     * Network Extension (`TunnelPlan.of`). No default: each engine states
     * it, since the wrong answer is either a lookup a simulation does not
     * need or a start that throws on a platform that cannot look up.
     */
    val resolvesProxy: Boolean

    /**
     * Starts the engine on [plan] and returns once the request is accepted —
     * not once the tunnel is up; [EngineEvent.Running] says that.
     *
     * May throw — a missing binary, a missing driver, an unapproved system
     * extension are all routine failure modes for a real engine, not
     * exceptional ones. The caller surfaces the failure; this call does not
     * need to.
     */
    suspend fun start(plan: TunnelPlan)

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
     * Exists because a real engine can outlive this process: the daemon owns
     * the tunnel, so a relaunched app must ask rather than assume it starts
     * disconnected. An engine with no such notion returns null and the
     * controller stays `Disconnected`.
     */
    suspend fun currentState(): EngineState? = null

    /**
     * What this engine's host can do — today the one string that matters is
     * [CAPABILITY_IPV6]; the desktop daemon reports it in `Hello`, an Android
     * or iOS engine states it from what its platform routes. Read before the
     * config is generated, because the config's shape depends on it. Empty
     * when the engine cannot say, which the controller treats as "assume
     * nothing".
     */
    suspend fun capabilities(): Set<String> = emptySet()
}

sealed interface EngineEvent {
    /**
     * The tunnel is up. Exists because shoes' control API has no Starting
     * state and a GUI that shows Connected at `start()` is lying. [of] names
     * the session, as for [Died], when the engine can say: an engine whose
     * start blocks uninterruptibly may report a session up after the
     * controller has already handed a newer plan over, and the controller
     * ignores a Running that names another plan than its current one. Null
     * when the engine has nothing of its own in flight.
     */
    data class Running(
        val of: TunnelPlan? = null,
    ) : EngineEvent

    /** Cumulative counters since [Running]. */
    data class Traffic(
        val uploadBytes: Long,
        val downloadBytes: Long,
    ) : EngineEvent

    /**
     * Ended without [TunnelEngine.stop]; [reason] is the engine's message, or
     * null. [of] names the session that died — the plan it was started on —
     * when the engine can say: an engine that restarts a session on its own
     * may report its failure after the controller has already handed a newer
     * plan over, and the controller drops a death that names another plan
     * than its current one. Null when the engine has one session at a time
     * and nothing of its own in flight, like the daemon's.
     */
    data class Died(
        val reason: String?,
        val of: TunnelPlan? = null,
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
 * The capability that says IPv6 is routed into the tunnel rather than
 * rejected at the routing table. With it the config proxies v6; without it,
 * one that drops v6, because proxying packets the platform's own routes never
 * deliver would be a lie about what the tunnel does. See
 * `docs/superpowers/specs/2026-10-24-desktop-ipv6-design.md`.
 */
const val CAPABILITY_IPV6 = "ipv6"

/**
 * Where the controller writes one line per transition — the engine log a
 * user can read in the app or attach to a report. Must never throw: it is
 * called on the collector that feeds engine events into the state machine.
 */
fun interface SessionLog {
    fun append(line: String)
}
