package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.TrafficSample
import com.github.kvn.engine.computeRates

/**
 * Service-side rate tracker — the parallel of [com.github.kvn.component.rememberTrafficRates]
 * for code that can't take a Compose dependency.
 *
 * Holds the previous-up and previous-down samples; each [update] call computes
 * the per-second rate against the new cumulative byte counters. [reset] clears
 * the previous samples so a fresh connect doesn't carry stale state forward.
 *
 * Not thread-safe — assumes calls are serialized by the service's coroutine
 * scope (the only writer is the `onTrafficUpdate` callback, which is single-
 * threaded for a given session).
 */
internal class TrafficRateTracker {
    private var prevUp: TrafficSample? = null
    private var prevDn: TrafficSample? = null

    fun update(
        uploadBytes: Long,
        downloadBytes: Long,
    ): TrafficRates {
        val now = System.currentTimeMillis()
        val curUp = TrafficSample(uploadBytes, now)
        val curDn = TrafficSample(downloadBytes, now)
        val up = prevUp?.let { computeRates(it, curUp).uploadBytesPerSec } ?: 0L
        val dn = prevDn?.let { computeRates(it, curDn).uploadBytesPerSec } ?: 0L
        prevUp = curUp
        prevDn = curDn
        return TrafficRates(uploadBytesPerSec = up, downloadBytesPerSec = dn)
    }

    fun reset() {
        prevUp = null
        prevDn = null
    }
}
