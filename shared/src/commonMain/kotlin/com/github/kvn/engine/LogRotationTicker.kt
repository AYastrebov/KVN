package com.github.kvn.engine

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.io.files.Path

private val log = Logger.withTag("KVN/LogRotation")

/**
 * Caps an engine log the engine itself never caps: every [intervalMs] it
 * asks the [store] to rotate, and when it did, hands the fresh current path
 * to [repoint] so the engine reopens it — `shoes_set_log_file` only rebinds
 * within the calling process, which is why the caller supplies that step.
 *
 * A timer rather than a hook on the engine's traffic callback: shoes
 * suppresses that callback when neither counter moved, so an idle tunnel
 * would never rotate — and an idle tunnel is the one writing fastest, since
 * a peer that never completes a handshake retries and logs while moving no
 * bytes. Sleeping is also its own clock, with no wall-clock arithmetic for
 * an NTP step to throw off. The iOS extension carries the same loop in
 * Swift, by hand.
 */
class LogRotationTicker(
    private val store: LogFileStore,
    private val repoint: (Path) -> Unit,
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
) {
    /** Rotates if the current segment has outgrown its cap and re-points the engine. Returns whether it did. */
    @IgnorableReturnValue
    fun rotateIfNeeded(): Boolean {
        if (!store.rotateIfNeeded()) return false
        repoint(store.currentPath())
        return true
    }

    /** The loop, for as long as [scope] lives. A failed check is logged and the next tick tries again. */
    fun start(scope: CoroutineScope): Job =
        scope.launch {
            while (true) {
                delay(intervalMs)
                runCatching { rotateIfNeeded() }
                    .onFailure { log.w(it) { "Log rotation check failed" } }
            }
        }

    companion object {
        const val DEFAULT_INTERVAL_MS = 30_000L
    }
}
