package com.github.kvn.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import com.github.kvn.engine.LatencyResult
import com.github.kvn.engine.TunnelPing
import com.github.kvn.screen.ConnectionPhase
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

/**
 * Anycast resolver reached through the tunnel. The number is the round trip
 * the user actually experiences over the VPN, not the distance to the server.
 * UDP rather than a TCP connect: see [TunnelPing] for why connect() lies here.
 */
private const val PING_HOST = "1.1.1.1"
private const val PING_PORT = 53
private val PING_INTERVAL = 10.seconds

/**
 * Probes [PING_HOST] through the tunnel while connected: once straight away,
 * then every [PING_INTERVAL]. Each probe is one DNS query and its answer.
 *
 * App sockets are routed into the tunnel (only private ranges are excluded),
 * which is exactly what makes this the tunnel's latency — and why the
 * disconnected-only server probe round never runs in this state. A failed
 * probe keeps the last good value rather than flickering to a dash; the
 * placeholder is only shown before the first result.
 */
@Composable
internal fun rememberTunnelPing(phase: ConnectionPhase): State<LatencyResult> =
    produceState<LatencyResult>(LatencyResult.NotMeasured, phase) {
        when (phase) {
            ConnectionPhase.Connected -> {
                value = LatencyResult.Measuring
                while (true) {
                    val result = TunnelPing.probe(PING_HOST, PING_PORT)
                    if (result is LatencyResult.Healthy || value !is LatencyResult.Healthy) value = result
                    delay(PING_INTERVAL)
                }
            }
            ConnectionPhase.Disconnected -> value = LatencyResult.NotMeasured
            else -> { /* keep last value during Connecting / Disconnecting / Error */ }
        }
    }
