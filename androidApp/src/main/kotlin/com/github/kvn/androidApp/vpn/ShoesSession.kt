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
 * `Result.failure`) via `runCatching { … }.onFailure { ensureActive() }`.
 */
class ShoesSession(
    private val log: Logger = Logger.withTag("KVN"),
) {
    @Volatile private var shoesHandle: Long = 0L
    @Volatile private var tunPfd: ParcelFileDescriptor? = null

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
     * On any failure (other than cancellation), closes [pfd], leaves the
     * session in stopped state, returns `Result.failure(throwable)`.
     * On success, returns `Result.success(handle)` with `handle > 0`.
     */
    suspend fun start(
        pfd: ParcelFileDescriptor,
        yamlFor: (tunFd: Int) -> String,
        protect: (fd: Int) -> Boolean,
        onTrafficUpdate: (uploadBytes: Long, downloadBytes: Long) -> Unit = { _, _ -> },
    ): Result<Long> = runCatching {
        // Stored before anything that can throw, so a failure below still
        // reaches stop() and closes it.
        tunPfd = pfd
        val tunFd = pfd.fd
        val yaml = yamlFor(tunFd)
        val handle = ShoesNative.start(yaml, protect, onTrafficUpdate)
        require(handle > 0) {
            ShoesNative.getLastError() ?: "shoes failed to start (handle = $handle)"
        }
        shoesHandle = handle
        log.i { "Started; handle=$handle" }
        handle
    }.onFailure {
        currentCoroutineContext().ensureActive()    // re-throws on cancel
        stop()                                      // rollback on real failures
    }

    /**
     * Idempotent: stops shoes, then closes the TUN fd. After this, both are
     * zero/null. Returns whether the TUN is confirmed released — true when
     * there was nothing to stop.
     *
     * Order matters — shoes is reading the descriptor until it stops, and the
     * close is what actually takes the TUN interface down.
     *
     * Since shoes 0.2.18, [ShoesNative.stop] reports whether the engine
     * confirmed the stop within its 5 s bound. On `false` the engine may
     * still be reading the descriptor, so closing it would hand the fd
     * number to the next socket this process opens while shoes still reads
     * it — the descriptor is deliberately leaked instead (the TUN interface
     * then stays up until the process exits, which is the lesser failure),
     * and the caller learns that it cannot claim the tunnel is down.
     */
    fun stop(): Boolean {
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
            log.e { "shoes did not release the TUN fd in time; leaking it instead of closing" }
        }
        tunPfd = null
        return released
    }
}
