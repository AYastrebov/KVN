package com.github.kvn.engine

/**
 * Outcome of a latency probe against a server's `host:port`.
 *
 * `Measuring` and `NotMeasured` exist so the UI can render the per-row state
 * as a single sealed type without a separate "is currently probing" boolean.
 */
sealed class LatencyResult {
    data class Healthy(
        val latencyMs: Long,
    ) : LatencyResult()

    data class Dead(
        val reason: String,
    ) : LatencyResult()

    data object Measuring : LatencyResult()

    data object NotMeasured : LatencyResult()
}
