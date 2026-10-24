package com.github.kvn.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.github.kvn.engine.TrafficRateTracker
import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

/**
 * Derive instantaneous up/down rates from cumulative byte counters in
 * [VpnState.Connected]. Returns zero rates when not Connected.
 *
 * Ticks on its own 1Hz timer (rather than reacting to [state] changes) so the
 * rate naturally decays to 0 when traffic stops: even if the engine emits no
 * "idle" callback, each tick re-reads the latest cumulative bytes and the
 * shared [TrafficRateTracker] computes the delta against the previous sample.
 * Constant bytes → zero delta → zero rate.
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
        val tracker = TrafficRateTracker()
        while (true) {
            delay(1.seconds)
            val s = currentState
            rates =
                if (s is VpnState.Connected) {
                    tracker.update(s.uploadBytes, s.downloadBytes)
                } else {
                    tracker.reset()
                    TrafficRates(0L, 0L)
                }
        }
    }
    return rates
}
