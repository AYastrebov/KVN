package com.github.kvn.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.TrafficSample
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.computeRates
import kotlin.time.Clock

/**
 * Derive instantaneous up/down rates from successive [VpnState.Connected]
 * samples. Returns zero rates when not Connected.
 *
 * Internal state: previous-up sample + previous-down sample. Both reset to
 * `null` whenever [state] is not Connected, so reconnects re-seed cleanly.
 *
 * Caller is responsible for displaying both rates and (separately) the
 * cumulative bytes from `state.uploadBytes` / `state.downloadBytes`.
 */
@Composable
fun rememberTrafficRates(state: VpnState): TrafficRates {
    var rates by remember { mutableStateOf(TrafficRates(0L, 0L)) }
    var prevUp by remember { mutableStateOf<TrafficSample?>(null) }
    var prevDn by remember { mutableStateOf<TrafficSample?>(null) }

    LaunchedEffect(state) {
        if (state is VpnState.Connected) {
            val now = Clock.System.now().toEpochMilliseconds()
            val curUp = TrafficSample(state.uploadBytes, now)
            val curDn = TrafficSample(state.downloadBytes, now)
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
        } else {
            rates = TrafficRates(0L, 0L)
            prevUp = null
            prevDn = null
        }
    }
    return rates
}
