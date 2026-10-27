package com.github.kvn.androidApp.vpn

/**
 * The engine's one session at a time, and the [LivenessWatch] over it.
 *
 * A session is an identity ([S], compared with `===`): one per start, so a
 * rebuild on the same plan is still a new one. Registration, the observer's
 * start and stop, and [shutdown] are decided under one lock, since
 * [shutdown] runs on the main thread and cannot wait for a start in flight:
 * either the start registers and shutdown then unregisters, or shutdown
 * comes first and [register] refuses.
 *
 * A session that ends on its own is released here, by identity: one that a
 * stop took meanwhile, or a start replaced, is left alone, the observer
 * stopping under the lock and shoes by [release] of that session only.
 */
internal class SessionRegistry<S : Any>(
    /** A [LivenessWatch] for a new session, given the release that session needs. */
    private val watchFor: (release: () -> Boolean) -> LivenessWatch,
    /** Under the lock, as a session registers. */
    private val onRegister: () -> Unit,
    /** Under the lock, as a dead session is released or the registry shuts down. */
    private val onUnregister: () -> Unit,
    /** Stops shoes for that session only; blocking, outside the lock. */
    private val release: (S) -> Unit,
) {
    private val lock = Any()
    private var session: S? = null
    private var shutDown = false

    /**
     * The latest session's watch. Kept after a death has released the
     * session, until the next stop has waited for its report: the session is
     * gone by then, the report may not be.
     */
    private var watch: LivenessWatch? = null

    /** The live session; null between sessions. */
    val current: S? get() = synchronized(lock) { session }

    /** Throws unless a session could register now: for a start, before the expensive part. */
    fun checkIdle() {
        synchronized(lock) {
            check(!shutDown) { "the service is shutting down" }
            check(session == null) { "a session is already running; the controller stops it before starting another" }
        }
    }

    /** Registers [new] and starts its watch; false, with nothing registered, after [shutdown]. */
    fun register(new: S): Boolean =
        synchronized(lock) {
            if (shutDown) return false
            session = new
            watch = watchFor { releaseDead(new) }
            onRegister()
            true
        }

    /**
     * For a requested stop, before it stops shoes: no check acts from now
     * on, because shoes reports not running from the moment its stop begins,
     * and a death already being reported has gone out when this returns, so
     * the controller cannot take it for the session it starts next.
     */
    suspend fun awaitWatch() {
        synchronized(lock) { watch }?.end()
    }

    /** For a requested stop, once shoes is down. */
    fun clear() {
        synchronized(lock) { session = null }
    }

    /** Terminal, and synchronous for `onDestroy`: a death being reported may be cut short. */
    fun shutdown() {
        synchronized(lock) {
            shutDown = true
            watch?.cancel()
            onUnregister()
            session = null
        }
    }

    private fun releaseDead(dead: S): Boolean {
        synchronized(lock) {
            if (session !== dead) return false
            onUnregister()
        }
        release(dead)
        synchronized(lock) { if (session === dead) session = null }
        return true
    }
}
