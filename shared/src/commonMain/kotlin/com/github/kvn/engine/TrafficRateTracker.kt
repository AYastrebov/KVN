package com.github.kvn.engine

import kotlin.time.Clock

/**
 * Per-second rates from cumulative byte counters, one sample pair at a time.
 *
 * The Android service feeds it from the engine's traffic callback for the
 * notification; the Compose status pane feeds it from its own 1 Hz tick so
 * the rate decays to zero when traffic stops. One implementation for both,
 * over [computeRates]. Not thread-safe: each owner calls it from one place.
 * [now] is injectable so a test can drive the clock.
 */
class TrafficRateTracker(
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private var prevUp: TrafficSample? = null
    private var prevDn: TrafficSample? = null

    /** The rates since the previous call; zero on the first sample after construction or [reset]. */
    fun update(
        uploadBytes: Long,
        downloadBytes: Long,
    ): TrafficRates {
        val at = now()
        val curUp = TrafficSample(uploadBytes, at)
        val curDn = TrafficSample(downloadBytes, at)
        val up = prevUp?.let { computeRates(it, curUp).uploadBytesPerSec } ?: 0L
        val dn = prevDn?.let { computeRates(it, curDn).uploadBytesPerSec } ?: 0L
        prevUp = curUp
        prevDn = curDn
        return TrafficRates(uploadBytesPerSec = up, downloadBytesPerSec = dn)
    }

    /** Forget the previous samples, so a fresh session does not carry stale numbers into its first rate. */
    fun reset() {
        prevUp = null
        prevDn = null
    }
}
