package com.github.kvn.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.TrafficSample
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.computeRates
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/**
 * Derive instantaneous up/down rates from cumulative byte counters in
 * [VpnState.Connected]. Returns zero rates when not Connected.
 *
 * Ticks on its own 1Hz timer (rather than reacting to [state] changes) so the
 * rate naturally decays to 0 when traffic stops: even if the engine emits no
 * "idle" callback, each tick re-reads the latest cumulative bytes and computes
 * the delta against the previous sample. Constant bytes → zero delta → zero
 * rate.
 *
 * MutableStateFlow dedupes structurally equal values, so a state-change-keyed
 * effect alone would never fire on idle ticks; that's why the wall-clock timer
 * here is load-bearing.
 */
@Composable
fun rememberTrafficRates(state: VpnState): TrafficRates {
    val currentState by rememberUpdatedState(state)
    var rates by remember { mutableStateOf(TrafficRates(0L, 0L)) }

    LaunchedEffect(Unit) {
        var prevUp: TrafficSample? = null
        var prevDn: TrafficSample? = null
        while (true) {
            delay(1.seconds)
            val s = currentState
            if (s !is VpnState.Connected) {
                rates = TrafficRates(0L, 0L)
                prevUp = null
                prevDn = null
                continue
            }
            val now = Clock.System.now().toEpochMilliseconds()
            val curUp = TrafficSample(s.uploadBytes, now)
            val curDn = TrafficSample(s.downloadBytes, now)
            val pUp = prevUp
            val pDn = prevDn
            rates =
                if (pUp != null && pDn != null) {
                    TrafficRates(
                        uploadBytesPerSec = computeRates(pUp, curUp).uploadBytesPerSec,
                        downloadBytesPerSec = computeRates(pDn, curDn).uploadBytesPerSec,
                    )
                } else {
                    TrafficRates(0L, 0L)
                }
            prevUp = curUp
            prevDn = curDn
        }
    }
    return rates
}
