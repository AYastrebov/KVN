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
    suspend fun start(paths: DesktopPaths)

    /**
     * Stops the engine. Idempotent; returns once it is down.
     *
     * May throw if it cannot confirm the tunnel is down — the caller must
     * treat that as "state unknown", not as "stopped".
     */
    suspend fun stop()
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
