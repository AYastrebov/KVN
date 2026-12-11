package com.github.kvn.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import com.github.kvn.engine.LatencyResult
import com.github.kvn.screen.ConnectionPhase
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

private val PING_INTERVAL = 10.seconds

/**
 * Probes through the tunnel ([TunnelChecks.ping]) while connected: once straight away,
 * then every [PING_INTERVAL]. Each probe is one DNS query and its answer.
 *
 * App sockets are routed into the tunnel (only private ranges are excluded),
 * which is exactly what makes this the tunnel's latency — and why the
 * disconnected-only server probe round never runs in this state. A failed
 * probe keeps the last good value rather than flickering to a dash; the
 * placeholder is only shown before the first result.
 */
@Composable
internal fun rememberTunnelPing(phase: ConnectionPhase): State<LatencyResult> {
    val checks = LocalTunnelChecks.current
    return produceState<LatencyResult>(LatencyResult.NotMeasured, phase) {
        when (phase) {
            ConnectionPhase.Connected -> {
                value = LatencyResult.Measuring
                while (true) {
                    val result = checks.ping()
                    if (result is LatencyResult.Healthy || value !is LatencyResult.Healthy) value = result
                    delay(PING_INTERVAL)
                }
            }
            ConnectionPhase.Disconnected -> value = LatencyResult.NotMeasured
            else -> { /* keep last value during Connecting / Disconnecting / Error */ }
        }
    }
}
