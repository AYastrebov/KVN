package com.github.kvn.latency

import com.github.kvn.engine.LatencyResult

/**
 * Coarse priority used by [sortedByLatency]: Healthy first, then in-flight
 * Measuring, then unprobed, then Dead. Within each bucket the secondary
 * comparator (ms ascending) and stable tiebreak (manual order) decide order.
 */
internal enum class LatencyBucket {
    HEALTHY,
    MEASURING,
    NOT_MEASURED,
    DEAD,
    ;

    companion object {
        fun of(result: LatencyResult?): LatencyBucket =
            when (result) {
                is LatencyResult.Healthy -> HEALTHY
                LatencyResult.Measuring -> MEASURING
                null, LatencyResult.NotMeasured -> NOT_MEASURED
                is LatencyResult.Dead -> DEAD
            }
    }
}
