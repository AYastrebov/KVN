package com.github.kvn.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.LatencyResult
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.maskAddress
import com.github.kvn.net.PublicIpInfo
import com.github.kvn.theme.AppTheme
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.hide_addresses
import kvn.sharedui.generated.resources.show_addresses
import kvn.sharedui.generated.resources.tap_to_connect
import org.jetbrains.compose.resources.stringResource

/** Below the clock's line box, before the exit IP. */
private val TIMER_TO_IP_GAP = 16.dp

/** The exit IP's own tap-target padding, above and below its line. */
private val IP_TEXT_V_PADDING = 4.dp

/** Between the exit IP and its country line. */
private val IP_TO_COUNTRY_GAP = 4.dp

/** Below the country line, before the traffic rows. */
private val IP_TO_TRAFFIC_GAP = 20.dp

/** Room under the two traffic rows so the slot does not end flush against them. */
private val TRAFFIC_BLOCK_SLACK = 20.dp

/** Between the stacked read-out's lines when nothing is pinned. */
private val STACK_LINE_GAP = 4.dp

private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_PER_HOUR = 3600

/**
 * Fixed-height slot for the status block below the power button.
 *
 * Reserving the space here — instead of letting the AnimatedVisibility children
 * grow and shrink the column — keeps the power button from jumping every time
 * the timer/IP/hint appears or disappears. Each section is its own one-child
 * Column pinned to TopCenter at a fixed offset, so a visibility transition on
 * one section never shifts another; an earlier single shared Column made
 * traffic jump as IP/country loaded. The offsets come from [statusSlotMetrics]
 * — fixed for a given font scale, not for all of them.
 */
@Composable
internal fun StatusSlot(
    readout: StatusReadout,
    slot: StatusSlotMetrics,
    onToggleHideAddresses: () -> Unit,
) {
    Box(
        modifier = Modifier.height(slot.height).fillMaxWidth(),
    ) {
        TimerBlock(readout, Modifier.align(Alignment.TopCenter))
        ExitIpBlock(
            readout,
            onToggleHideAddresses,
            Modifier.align(Alignment.TopCenter).padding(top = slot.ipTop),
        )
        TrafficBlock(
            readout.vpnState,
            Modifier.align(Alignment.TopCenter).padding(top = slot.trafficTop),
        )
        DisconnectedHint(
            visible = readout.vpnState == VpnState.Disconnected,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

/** Where each section of [StatusSlot] sits, and how much room the slot reserves for all of them. */
@Immutable
internal data class StatusSlotMetrics(
    val ipTop: Dp,
    val trafficTop: Dp,
    val height: Dp,
)

/**
 * [StatusSlot]'s offsets, measured off the text rather than hardcoded.
 *
 * The sections are pinned so they cannot shove each other around, which means
 * each offset has to clear the line above it. The lines are sized in sp and the
 * offsets in dp, so a hardcoded 44 dp that fit a 28 sp clock at font scale 1.0
 * had the exit IP drawn over that clock by scale 1.5 — the overlap the short
 * arrangement was already fixed for. Deriving them keeps the same figures at
 * scale 1.0 and grows them with the type.
 */
@Composable
internal fun statusSlotMetrics(): StatusSlotMetrics {
    val type = AppTheme.type
    val density = LocalDensity.current
    return remember(type, density) {
        with(density) {
            val ipTop = type.clock.lineHeight.toDp() + TIMER_TO_IP_GAP
            val trafficTop =
                ipTop +
                    type.readout.lineHeight.toDp() + IP_TEXT_V_PADDING * 2 +
                    IP_TO_COUNTRY_GAP + type.readoutSmall.lineHeight.toDp() + IP_TO_TRAFFIC_GAP
            StatusSlotMetrics(
                ipTop = ipTop,
                trafficTop = trafficTop,
                // The two traffic rows and the space between them.
                height = trafficTop + type.readoutSmall.lineHeight.toDp() * 2 + TRAFFIC_BLOCK_SLACK,
            )
        }
    }
}

/**
 * The same read-out as [StatusSlot], stacked normally rather than pinned at
 * fixed offsets.
 *
 * The offsets exist to stop the power button jumping as sections appear; in
 * the short arrangement the button is beside the read-out, not above it, so
 * nothing jumps. Pinning here actively hurts: the column is about 200 dp wide,
 * every line wraps at a large font scale, and sections at fixed offsets then
 * overlap each other.
 */
@Composable
internal fun StatusStack(
    readout: StatusReadout,
    onToggleHideAddresses: () -> Unit,
) {
    Column(
        // Wrap-content: the short arrangement centres the button and this stack
        // as one group, which it cannot do if the stack claims the pane's whole
        // width.
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(STACK_LINE_GAP),
    ) {
        TimerBlock(readout)
        ExitIpBlock(readout, onToggleHideAddresses)
        TrafficBlock(readout.vpnState)
        DisconnectedHint(visible = readout.vpnState == VpnState.Disconnected)
    }
}

/**
 * The connection clock, alone on its line.
 *
 * The tunnel ping used to trail it, baseline-aligned. That made the pair a
 * group, and a centred group is centred on the pair — so the clock itself sat
 * left of the exit IP and the traffic rows under it, and the column read as
 * misaligned. The ping is a property of where the tunnel comes out, so it went
 * to the country line with the rest of that; see [ExitIpBlock].
 */
@Composable
private fun TimerBlock(
    readout: StatusReadout,
    modifier: Modifier = Modifier,
) {
    val isConnectedOrDisconnecting =
        readout.vpnState is VpnState.Connected || readout.vpnState == VpnState.Disconnecting
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedVisibility(
            visible = isConnectedOrDisconnecting,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            Text(
                text = formatTime(readout.connectionSeconds),
                style = AppTheme.type.clock,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
        }
    }

    // Public IP + country (proxy exit). Pinned a clock's line height below
    // the timer; appears only after the lookup succeeds.
}

/**
 * Where the tunnel comes out: the exit IP, and under it the country and the
 * round trip to the server. Tapping the IP masks it.
 *
 * Gated on the connection rather than on the lookup, because the ping is a
 * measurement of the tunnel and does not wait for ipwho.is — a failed or slow
 * address lookup should not take the latency reading with it. The IP line is
 * simply absent until it resolves.
 */
@Composable
private fun ExitIpBlock(
    readout: StatusReadout,
    onToggleHideAddresses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isConnectedOrDisconnecting =
        readout.vpnState is VpnState.Connected || readout.vpnState == VpnState.Disconnecting
    // Resolved here rather than at the tap target: stringResource is composable
    // and the Text sits inside a lambda where reading it each pass is wasteful.
    val revealLabel =
        stringResource(if (readout.hideAddresses) Res.string.show_addresses else Res.string.hide_addresses)
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedVisibility(
            visible = isConnectedOrDisconnecting,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            val tunnelPing by rememberTunnelPing(readout.phase)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(IP_TO_COUNTRY_GAP),
            ) {
                readout.ipInfo?.let { info ->
                    // Tapping the value toggles the same persisted
                    // setting the sheet's eye button drives, rather
                    // than a separate temporary peek — one piece of
                    // state, two ways to reach it.
                    Text(
                        text = if (readout.hideAddresses) maskAddress(info.ip) else info.ip,
                        style = AppTheme.type.readout,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier =
                            Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable(
                                    onClickLabel = revealLabel,
                                    role = Role.Button,
                                    onClick = onToggleHideAddresses,
                                )
                                // Widens the tap target past the
                                // glyph box without moving the text.
                                .padding(horizontal = 12.dp, vertical = IP_TEXT_V_PADDING),
                    )
                }
                LocationLine(info = readout.ipInfo, ping = tunnelPing)
            }
        }
    }

    // Traffic — pinned at a fixed position regardless of whether
    // the IP block is visible. Rates reset to zero in
    // rememberTrafficRates when not Connected.
}

/** Flag, country and the round trip to the server — where the tunnel comes out. */
@Composable
private fun LocationLine(
    info: PublicIpInfo?,
    ping: LatencyResult,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // PingLine leads with its own middot, so this is the space before the
        // dot rather than the whole visual gutter.
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        info?.flagEmoji?.let { flag ->
            Text(text = flag, style = AppTheme.type.readoutSmall)
        }
        info?.country?.let { country ->
            Text(
                text = country,
                style = AppTheme.type.readoutSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
            )
        }
        // No leading middot when the lookup has not landed yet: there is
        // nothing on the line for it to separate from.
        PingLine(result = ping, afterLabel = info?.country != null)
    }
}

/**
 * Upload and download, pinned at a fixed offset whether or not the IP block is
 * visible. Rates reset to zero in rememberTrafficRates when not Connected.
 */
@Composable
private fun TrafficBlock(
    vpnState: VpnState,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedVisibility(
            visible = vpnState is VpnState.Connected,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            val rates = rememberTrafficRates(vpnState)
            val connected = vpnState as? VpnState.Connected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TrafficLine(
                    direction = TrafficDirection.Up,
                    rateBytesPerSec = rates.uploadBytesPerSec,
                    cumulativeBytes = connected?.uploadBytes ?: 0L,
                )
                TrafficLine(
                    direction = TrafficDirection.Down,
                    rateBytesPerSec = rates.downloadBytesPerSec,
                    cumulativeBytes = connected?.downloadBytes ?: 0L,
                )
            }
        }
    }

    // Hint text when disconnected — overlays the connected-info
    // group at the same TopCenter anchor so it stays put across
    // state transitions instead of riding the timer/IP collapse.
}

// Extracted into its own composable so AnimatedVisibility resolves to the
// standalone overload — calling it inline inside the Box/Column nest in
// MainScreen tripped a Kotlin 2.4 overload-resolution edge case that picked
// ColumnScope.AnimatedVisibility despite the @LayoutScopeMarker DslMarker.
@Composable
private fun DisconnectedHint(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Text(
            text = stringResource(Res.string.tap_to_connect),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            textAlign = TextAlign.Center,
        )
    }
}

private fun formatTime(totalSeconds: Long): String {
    val hours = totalSeconds / SECONDS_PER_HOUR
    val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return "${hours.toString().padStart(2, '0')}:" +
        "${minutes.toString().padStart(2, '0')}:" +
        seconds.toString().padStart(2, '0')
}
