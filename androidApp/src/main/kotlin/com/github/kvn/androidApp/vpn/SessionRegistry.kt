package com.github.kvn.androidApp.vpn

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The engine's one session at a time, and the order its start, its stop and
 * its death are handled in.
 *
 * A session is named by the handle shoes' start returned for it, a session
 * id since shoes 0.9.0: one per start, so a rebuild on the same plan is
 * still a new one. Registration, the observer's start and stop, and
 * [shutdown] are decided under one lock, since [shutdown] runs on the main
 * thread and cannot wait for a start in flight: either the start registers
 * and shutdown then unregisters, or shutdown comes first and the start is
 * refused.
 *
 * shoes reports a death from a thread that must not block, so the engine
 * hands it to [died] on a coroutine, and a start or a stop can run
 * meanwhile. The three take turns: a death handed over during a start is
 * handled once that start has registered its session and said so, and a stop
 * waits for a death being reported, so the death is out before the
 * controller can start a newer session it would otherwise be taken for.
 */
internal class SessionRegistry<S : SessionRegistry.Entry>(
    /** Under the lock, as a session registers. */
    private val onRegister: () -> Unit,
    /** Under the lock, as a session is stopped, dies or the registry shuts down. */
    private val onUnregister: () -> Unit,
    /** Stops shoes and releases the TUN, outside the lock; true when the TUN is confirmed released. */
    private val release: suspend () -> Boolean,
) {
    /** What the registry needs of a session. */
    interface Entry {
        /** The handle shoes' start returned for it. */
        val handle: Long
    }

    private val lock = Any()
    private var session: S? = null
    private var shutDown = false

    /** Held by a start, a stop, or a death being handled. */
    private val turn = Mutex()

    /** The live session; null between sessions. */
    val current: S? get() = synchronized(lock) { session }

    /**
     * Brings a session up and registers it, then tells of it with
     * [started] before any death of it is handled. Throws, before
     * [bringUp], unless the registry is idle; and after [shutdown], with the
     * session released.
     */
    suspend fun start(
        bringUp: suspend () -> S,
        started: suspend () -> Unit,
    ) {
        turn.withLock {
            synchronized(lock) {
                check(!shutDown) { "the service is shutting down" }
                check(
                    session == null,
                ) { "a session is already running; the controller stops it before starting another" }
            }
            val new = bringUp()
            val registered =
                synchronized(lock) {
                    if (!shutDown) {
                        session = new
                        onRegister()
                    }
                    !shutDown
                }
            if (!registered) {
                val _ = release()
                error("the engine has been shut down")
            }
            started()
        }
    }

    /** Stops the live session, if any; idempotent. Returns what [release] does. */
    suspend fun stop(): Boolean =
        turn.withLock {
            synchronized(lock) { unregister() }
            release()
        }

    /** Terminal, and synchronous for `onDestroy`: a death being handled may still be reported. */
    fun shutdown() {
        synchronized(lock) {
            shutDown = true
            unregister()
        }
    }

    /**
     * Handles shoes' report that the session with [handle] stopped on its
     * own: releases it as a stop would, then [report]s it. The controller
     * forgets a dead session without stopping it, and a service whose TUN is
     * still established cannot end. Does neither once a stop, a newer start
     * or [shutdown] got there first. A leaked release is not reported here:
     * the next start is refused with the reason, as after any stop that leaked.
     */
    suspend fun died(
        handle: Long,
        report: suspend () -> Unit,
    ) {
        turn.withLock {
            val taken =
                synchronized(lock) {
                    (session?.handle == handle).also { if (it) unregister() }
                }
            if (!taken) return
            val _ = release()
            report()
        }
    }

    /** Under [lock]. */
    private fun unregister() {
        onUnregister()
        session = null
    }
}
