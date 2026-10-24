package com.github.kvn.engine

import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

/**
 * Per-second rates from cumulative byte counters, one sample pair at a time.
 *
 * The Android service feeds it from the engine's traffic callback for the
 * notification; the Compose status pane feeds it from its own 1 Hz tick so
 * the rate decays to zero when traffic stops. One implementation for both,
 * over [bytesPerSecond].
 *
 * Time comes from a monotonic source by default: a wall clock that steps
 * (NTP) between two samples would read as a 1 ms or a negative interval and
 * print a rate a thousand times off. [now] is injectable so a test can drive
 * it.
 *
 * Ownership: [update] has one caller per instance, but [reset] may come from
 * another thread (the Android service resets on teardown while the callback
 * ran on the engine's thread), so the fields are volatile for visibility.
 * That is not a lock: a caller must [reset] only after the callback source
 * has stopped delivering — on Android, after `ShoesSession.stop()` returned —
 * or a callback still in flight could write a sample the next session reads.
 */
class TrafficRateTracker(
    private val now: () -> Long = monotonicMillis(),
) {
    @Volatile
    private var prevUp: TrafficSample? = null

    @Volatile
    private var prevDn: TrafficSample? = null

    /** The rates since the previous call; zero on the first sample after construction or [reset]. */
    fun update(
        uploadBytes: Long,
        downloadBytes: Long,
    ): TrafficRates {
        val at = now()
        val curUp = TrafficSample(uploadBytes, at)
        val curDn = TrafficSample(downloadBytes, at)
        val up = prevUp?.let { bytesPerSecond(it, curUp) } ?: 0L
        val dn = prevDn?.let { bytesPerSecond(it, curDn) } ?: 0L
        prevUp = curUp
        prevDn = curDn
        return TrafficRates(uploadBytesPerSec = up, downloadBytesPerSec = dn)
    }

    /** Forget the previous samples, so a fresh session does not carry stale numbers into its first rate. */
    fun reset() {
        prevUp = null
        prevDn = null
    }

    private companion object {
        /** Milliseconds since this tracker was made, from the platform's monotonic clock. */
        fun monotonicMillis(): () -> Long {
            val origin = TimeSource.Monotonic.markNow()
            return { origin.elapsedNow().inWholeMilliseconds }
        }
    }
}
