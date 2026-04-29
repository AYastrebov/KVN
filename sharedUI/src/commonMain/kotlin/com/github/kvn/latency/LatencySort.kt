package com.github.kvn.latency

import com.github.kvn.engine.LatencyResult
import com.github.kvn.viewmodel.SavedConfig

/**
 * Returns a list ordered Healthy-first-by-ms, then Measuring, then NotMeasured,
 * then Dead. Within each bucket the receiver's original order is preserved
 * (stable tiebreak), so the user's manual order survives across re-sorts.
 *
 * Captures the original index in a `Map` once so `compareBy` is `O(1)` per
 * lookup rather than `O(n)` via `List.indexOf`.
 */
fun List<SavedConfig>.sortedByLatency(results: Map<String, LatencyResult>): List<SavedConfig> {
    val originalIndex = withIndex().associate { (i, c) -> c.id to i }
    return sortedWith(
        compareBy(
            { LatencyBucket.of(results[it.id]) },
            { (results[it.id] as? LatencyResult.Healthy)?.latencyMs ?: Long.MAX_VALUE },
            { originalIndex[it.id] ?: 0 },
        ),
    )
}
