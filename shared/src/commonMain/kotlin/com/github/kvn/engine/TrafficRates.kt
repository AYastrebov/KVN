package com.github.kvn.engine

/**
 * One sample of a single direction's cumulative byte counter, paired with the
 * monotonic time at which it was taken.
 */
data class TrafficSample(
    val bytes: Long,
    val timeMillis: Long,
)

/**
 * Instantaneous transfer rate, both directions. Producers compute one direction
 * at a time via [computeRates] and assemble both fields manually.
 */
data class TrafficRates(
    val uploadBytesPerSec: Long,
    val downloadBytesPerSec: Long,
)

/**
 * Compute the per-second rate for one direction from two consecutive cumulative
 * samples. Handles edge cases:
 *
 *  - zero or negative elapsed → clamped to 1 ms (avoids divide-by-zero; first-tick
 *    samples may produce a large transient rate, which the caller treats as noise)
 *  - `curr.bytes < prev.bytes` → zero (reconnect resets the engine's counter to 0;
 *    we don't emit a negative rate)
 *
 * The `downloadBytesPerSec` field of the returned [TrafficRates] is always 0;
 * callers compose both directions explicitly. This keeps the helper a pure
 * single-direction operation.
 */
private const val MILLIS_PER_SECOND = 1000L

fun computeRates(
    prev: TrafficSample,
    curr: TrafficSample,
): TrafficRates {
    val elapsedMs = (curr.timeMillis - prev.timeMillis).coerceAtLeast(1)
    val deltaBytes = (curr.bytes - prev.bytes).coerceAtLeast(0)
    val bytesPerSec = (deltaBytes * MILLIS_PER_SECOND) / elapsedMs
    return TrafficRates(uploadBytesPerSec = bytesPerSec, downloadBytesPerSec = 0L)
}
