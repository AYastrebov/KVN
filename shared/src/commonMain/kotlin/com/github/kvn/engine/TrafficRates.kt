package com.github.kvn.engine

/**
 * One sample of a single direction's cumulative byte counter, paired with the
 * time it was taken — monotonic milliseconds from the sampler's own origin.
 */
data class TrafficSample(
    val bytes: Long,
    val timeMillis: Long,
)

/** Instantaneous transfer rate, both directions. */
data class TrafficRates(
    val uploadBytesPerSec: Long,
    val downloadBytesPerSec: Long,
)

private const val MILLIS_PER_SECOND = 1000L

/**
 * The per-second rate for one direction from two consecutive cumulative
 * samples. Edge cases:
 *
 *  - zero or negative elapsed → clamped to 1 ms (avoids divide-by-zero; first-tick
 *    samples may produce a large transient rate, which the caller treats as noise)
 *  - `curr.bytes < prev.bytes` → zero (reconnect resets the engine's counter to 0;
 *    we don't emit a negative rate)
 */
fun bytesPerSecond(
    prev: TrafficSample,
    curr: TrafficSample,
): Long {
    val elapsedMs = (curr.timeMillis - prev.timeMillis).coerceAtLeast(1)
    val deltaBytes = (curr.bytes - prev.bytes).coerceAtLeast(0)
    return (deltaBytes * MILLIS_PER_SECOND) / elapsedMs
}
