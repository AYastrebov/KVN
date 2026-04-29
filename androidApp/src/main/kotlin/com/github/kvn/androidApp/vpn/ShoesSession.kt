package com.github.kvn.androidApp.vpn

import android.os.ParcelFileDescriptor
import co.touchlab.kermit.Logger
import com.shoesproxy.ShoesNative
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
     * - Detaches [pfd]'s fd (ownership → Rust) and stores [pfd] for later close.
     * - Calls [yamlFor] with the detached fd to produce config YAML.
     * - Calls [ShoesNative.start] with [protect].
     * - After [INIT_PROBE_DELAY_MS], probes [ShoesNative.isRunning] to surface
     *   shoes' async config-parse failures.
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
        val tunFd = pfd.detachFd()
        tunPfd = pfd
        val yaml = yamlFor(tunFd)
        val handle = ShoesNative.start(yaml, protect, onTrafficUpdate)
        require(handle > 0) { "shoes failed to start (handle = $handle)" }
        shoesHandle = handle
        delay(INIT_PROBE_DELAY_MS)
        require(ShoesNative.isRunning()) {
            val lastError = ShoesNative.getLastError()
            lastError ?: "shoes engine failed to initialize (check logcat tag=shoes)"
        }
        log.i { "Started; handle=$handle" }
        handle
    }.onFailure {
        currentCoroutineContext().ensureActive()    // re-throws on cancel
        stop()                                      // rollback on real failures
    }

    /** Idempotent: stops shoes, releases [tunPfd]. After this, both are zero/null. */
    fun stop() {
        if (shoesHandle != 0L) {
            runCatching { ShoesNative.stop(shoesHandle) }
                .onFailure { log.e(it) { "ShoesNative.stop threw" } }
            shoesHandle = 0L
        }
        runCatching { tunPfd?.close() }
            .onFailure { log.e(it) { "tunPfd.close threw" } }
        tunPfd = null
    }

    companion object {
        const val INIT_PROBE_DELAY_MS = 500L
    }
}
