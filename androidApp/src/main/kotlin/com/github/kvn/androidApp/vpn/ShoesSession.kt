package com.github.kvn.androidApp.vpn

import android.os.ParcelFileDescriptor
import co.touchlab.kermit.Logger
import com.shoesproxy.ShoesNative
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Encapsulates the shoes engine lifecycle and the TUN fd handoff.
 *
 * Owns the [ShoesNative] handle and the [ParcelFileDescriptor] that backs the
 * TUN. After [start] succeeds, the caller is no longer responsible for either.
 * [stop] is idempotent and safe to call multiple times.
 *
 * Cancellation is propagated as `CancellationException` (never wrapped in
 * `Result.failure`) via `runCatching { … }.onFailure { stop(); ensureActive() }`
 * — after the rollback, which a cancelled start needs as much as a failed one.
 */
class ShoesSession(
    private val log: Logger = Logger.withTag("KVN"),
) {
    /**
     * One lock for every instance in the process: shoes itself is a process
     * singleton, and the service — this wrapper with it — is recreated on the
     * next connect, so a new instance deciding admission against only its own
     * state could enter the native start while an older instance's deferred
     * stop was still pending.
     */
    private val lock = processLock
    private var shoesHandle: Long = 0L
    private var tunPfd: ParcelFileDescriptor? = null

    /** True while [ShoesNative.start] is running — a blocking native call nothing can interrupt. */
    private var starting = false

    /** A [stop] that arrived during [starting]; the start's completion carries it out. */
    private var stopRequested = false

    /**
     * True once a stop could not confirm that shoes released the descriptor.
     * The descriptor is then leaked for the life of the process (closing it
     * would hand its number to the next socket while shoes may still read
     * it), the TUN interface stays up until the process exits, and no
     * session may start over it: every [stop] reports false and every
     * [start] fails until the app is restarted. Process-wide, not this
     * instance's: the service, and this wrapper with it, is recreated on the
     * next connect in the same process, and the leak outlives both.
     */
    val leaked: Boolean get() = leakedInProcess

    /** Set by [terminate]: the process is shutting the engine down, and no descriptor is accepted after it. */
    private var terminated = false

    /**
     * Hands [pfd] to shoes and starts the engine.
     *
     * - Stores [pfd] and passes its borrowed fd number to shoes. Ownership
     *   stays here: shoes runs the FFI under `DevicePolicy::BorrowedFd`, whose
     *   contract is that the host owns the descriptor and closes it, so shoes
     *   never closes it (`close_fd_on_drop` is false for that policy). Handing
     *   ownership away with `detachFd()` instead left nobody closing it, and
     *   the TUN interface outlived the disconnect.
     * - Calls [yamlFor] with that fd number to produce config YAML.
     * - Calls [ShoesNative.start] with [protect]. shoes parses, validates and
     *   builds its resolvers on the calling thread, so a non-positive return
     *   is a final verdict with the reason behind [ShoesNative.getLastError] —
     *   there is nothing to poll for afterwards.
     *
     * A [stop] that lands during the native call cannot interrupt it and must
     * not close the descriptor under it; it is recorded, and the start stops
     * the engine it got and closes the descriptor itself before failing.
     *
     * On any failure (other than cancellation), closes [pfd], leaves the
     * session in stopped state, returns `Result.failure(throwable)`.
     * On success, returns `Result.success(handle)` with `handle > 0`.
     */
    suspend fun start(
        pfd: ParcelFileDescriptor,
        yamlFor: (tunFd: Int) -> String,
        protect: (fd: Int) -> Boolean,
        onTrafficUpdate: (uploadBytes: Long, downloadBytes: Long) -> Unit = { _, _ -> },
    ): Result<Long> =
        runCatching {
            synchronized(lock) {
                // The checks and the registration are one step under the lock,
                // so a terminate() or a leak can never slip in between them
                // and find a descriptor it does not know about. A native start
                // of any instance still in flight — an older service's,
                // whose deferred stop has not run yet — refuses this one too:
                // its outcome is not known, and a leak would be found too late.
                if (leaked || terminated || startsInFlight > 0) {
                    runCatching { pfd.close() }
                    if (terminated) error("the engine has been shut down")
                    if (startsInFlight > 0) error("a previous session is still starting; try again in a moment")
                    error("a previous session's TUN descriptor was never released; restart the app to connect again")
                }
                // Stored before anything that can throw, so a failure below
                // still reaches stop() and closes it.
                tunPfd = pfd
                starting = true
                startsInFlight++
                stopRequested = false
            }
            // No native call is left to carry a recorded stop out when this
            // throws, so the marker must not outlive the attempt: with it set,
            // the rollback below and every later stop() would only record and
            // never release.
            val handle =
                runCatching { ShoesNative.start(yamlFor(pfd.fd), protect, onTrafficUpdate) }
                    .onFailure { synchronized(lock) { startFinished() } }
                    .getOrThrow()
            synchronized(lock) {
                startFinished()
                require(handle > 0) {
                    ShoesNative.getLastError() ?: "shoes failed to start (handle = $handle)"
                }
                shoesHandle = handle
                if (stopRequested) {
                    releaseLocked()
                    error("stopped while starting")
                }
            }
            log.i { "Started; handle=$handle" }
            handle
        }.onFailure {
            // Rollback first, then let a cancellation propagate: a start
            // cancelled by the service's destruction has nobody left to
            // release its descriptor afterwards.
            stop()
            currentCoroutineContext().ensureActive()
        }

    /**
     * Idempotent: stops shoes, then closes the TUN fd. After this, both are
     * zero/null. Returns whether the TUN is confirmed released — true when
     * there was nothing to stop, false for as long as [leaked].
     *
     * Order matters — shoes is reading the descriptor until it stops, and the
     * close is what actually takes the TUN interface down.
     *
     * During a [start]'s native call the stop is only recorded (false: not
     * released yet); the start carries it out when the call returns.
     *
     * Since shoes 0.2.18, [ShoesNative.stop] reports whether the engine
     * confirmed the stop within its 5 s bound. On `false` the engine may
     * still be reading the descriptor, so closing it would hand the fd
     * number to the next socket this process opens while shoes still reads
     * it — the descriptor is deliberately leaked instead (the TUN interface
     * then stays up until the process exits, which is the lesser failure),
     * and the caller learns that it cannot claim the tunnel is down.
     */
    fun stop(): Boolean =
        synchronized(lock) {
            if (starting) {
                stopRequested = true
                false
            } else {
                releaseLocked()
            }
        }

    /**
     * [stop], for the session started on [pfd] only: once that one is gone,
     * this leaves the engine alone and answers what [stop] would with
     * nothing to stop — for a release that a stop and a newer start
     * overtook (see [LivenessWatch]).
     */
    fun stop(pfd: ParcelFileDescriptor): Boolean =
        synchronized(lock) {
            if (pfd === tunPfd) releaseLocked() else !leaked
        }

    /**
     * Terminal [stop]: releases what there is and refuses every descriptor
     * handed over afterwards — for a service being destroyed while a start
     * may still be between establishing its TUN and registering it here.
     * Returns what [stop] would.
     */
    fun terminate(): Boolean =
        synchronized(lock) {
            terminated = true
            stop()
        }

    /** Under [lock]: the native call has returned, whatever it returned. */
    private fun startFinished() {
        starting = false
        startsInFlight--
    }

    /** Under [lock]. */
    private fun releaseLocked(): Boolean {
        var released = true
        if (shoesHandle != 0L) {
            released =
                runCatching { ShoesNative.stop(shoesHandle) }
                    .onFailure { log.e(it) { "ShoesNative.stop threw" } }
                    .getOrDefault(false)
            shoesHandle = 0L
        }
        if (released) {
            runCatching { tunPfd?.close() }
                .onFailure { log.e(it) { "tunPfd.close threw" } }
        } else {
            leakedInProcess = true
            log.e { "shoes did not release the TUN fd in time; leaking it instead of closing" }
        }
        tunPfd = null
        return released && !leaked
    }

    private companion object {
        /** See [lock]. */
        val processLock = Any()

        /** See [leaked]: the latch for the whole process, since the leaked descriptor is the process's. */
        @Volatile var leakedInProcess = false

        /** Native starts in flight across every instance; under [processLock]. */
        var startsInFlight = 0
    }
}
