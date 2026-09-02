package com.github.kvn.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.maskAddress
import com.github.kvn.layout.HeightMode
import com.github.kvn.screen.ConnectionPhase
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.connected
import kvn.sharedui.generated.resources.connecting
import kvn.sharedui.generated.resources.disconnected
import kvn.sharedui.generated.resources.disconnecting
import kvn.sharedui.generated.resources.error
import kvn.sharedui.generated.resources.hide_addresses
import kvn.sharedui.generated.resources.show_addresses
import kvn.sharedui.generated.resources.tap_to_connect
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.seconds

/** Height of the status slot: 120 dp of timer / IP / country, then two ~22 dp traffic rows. */
private val STATUS_SLOT_HEIGHT = 180.dp

/** Clears the status bar and the logs button in the tall arrangement. */
private val TALL_TOP_SPACE = 60.dp

/** Between the power button and the read-out when they sit side by side. */
private val SHORT_PANE_GAP = 24.dp
private val IP_BLOCK_TOP = 44.dp
private val TRAFFIC_BLOCK_TOP = 120.dp
private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_PER_HOUR = 3600

/**
 * Phase label, power button and the connected-state read-out.
 *
 * Two arrangements, chosen by [heightMode]: a centred column when the window is
 * tall enough, and a row — button beside the read-out — when it is not. 220 dp
 * of button stacked on 180 dp of read-out does not fit a phone held sideways.
 */
@Composable
internal fun StatusPane(
    readout: StatusReadout,
    heightMode: HeightMode,
    onPowerClick: () -> Unit,
    onToggleHideAddresses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (heightMode) {
        HeightMode.Regular ->
            Column(
                modifier = modifier,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(TALL_TOP_SPACE))

                PhaseLabel(readout.phase, MaterialTheme.typography.headlineLarge)

                Spacer(Modifier.weight(1f))

                PowerButton(state = readout.vpnState, onClick = onPowerClick)

                Spacer(Modifier.height(24.dp))

                StatusSlot(readout = readout, onToggleHideAddresses = onToggleHideAddresses)

                Spacer(Modifier.weight(1f))
            }
        HeightMode.Short ->
            ShortStatusPane(
                readout = readout,
                onPowerClick = onPowerClick,
                onToggleHideAddresses = onToggleHideAddresses,
                modifier = modifier,
            )
    }
}

/**
 * Landscape phone: the phase label across the top, the power button and the
 * read-out side by side under it.
 *
 * The label spans the full width rather than sharing the read-out's column.
 * That column is only about 200 dp wide here, and at the 1.15 font scale a
 * real device reported, "Disconnected" at `headlineLarge` overflowed it and
 * clipped mid-word. The read-out keeps the same fixed-offset slot as the tall
 * arrangement, so IP and traffic loading do not move the timer.
 */
@Composable
private fun ShortStatusPane(
    readout: StatusReadout,
    onPowerClick: () -> Unit,
    onToggleHideAddresses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))

        PhaseLabel(readout.phase, MaterialTheme.typography.headlineLarge)

        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SHORT_PANE_GAP),
        ) {
            PowerButton(state = readout.vpnState, onClick = onPowerClick)
            Box(modifier = Modifier.weight(1f)) {
                StatusStack(readout = readout, onToggleHideAddresses = onToggleHideAddresses)
            }
        }

        Spacer(Modifier.weight(1f))
    }
}

/**
 * The phase's name, cross-faded on change.
 *
 * Driven by the phase, not the state: the label only ever names the phase, and
 * VpnState.Connected(N1,M1) vs Connected(N2,M2) would otherwise re-run this
 * block — and blink the label — on every byte update from the traffic poll.
 */
@Composable
private fun PhaseLabel(
    phase: ConnectionPhase,
    style: TextStyle,
) {
    AnimatedContent(
        targetState = phase,
        transitionSpec = {
            (
                fadeIn(spring(stiffness = Spring.StiffnessLow)) +
                    scaleIn(initialScale = 0.92f, animationSpec = spring(stiffness = Spring.StiffnessLow))
            ).togetherWith(
                fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
                    scaleOut(
                        targetScale = 1.08f,
                        animationSpec = spring(stiffness = Spring.StiffnessMedium),
                    ),
            )
        },
    ) { labelPhase ->
        Text(
            text =
                when (labelPhase) {
                    ConnectionPhase.Connected -> stringResource(Res.string.connected)
                    ConnectionPhase.Disconnected -> stringResource(Res.string.disconnected)
                    ConnectionPhase.Connecting -> stringResource(Res.string.connecting)
                    ConnectionPhase.Disconnecting -> stringResource(Res.string.disconnecting)
                    ConnectionPhase.Failed -> stringResource(Res.string.error)
                },
            style = style,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Fixed-height slot for the status block below the power button.
 *
 * Reserving the space here — instead of letting the AnimatedVisibility children
 * grow and shrink the column — keeps the power button from jumping every time
 * the timer/IP/hint appears or disappears. Each section is its own one-child
 * Column pinned to TopCenter at a fixed offset, so a visibility transition on
 * one section never shifts another; an earlier single shared Column made
 * traffic jump as IP/country loaded.
 */
@Composable
private fun StatusSlot(
    readout: StatusReadout,
    onToggleHideAddresses: () -> Unit,
) {
    Box(
        modifier = Modifier.height(STATUS_SLOT_HEIGHT).fillMaxWidth(),
    ) {
        TimerBlock(readout, Modifier.align(Alignment.TopCenter))
        ExitIpBlock(
            readout,
            onToggleHideAddresses,
            Modifier.align(Alignment.TopCenter).padding(top = IP_BLOCK_TOP),
        )
        TrafficBlock(
            readout.vpnState,
            Modifier.align(Alignment.TopCenter).padding(top = TRAFFIC_BLOCK_TOP),
        )
        DisconnectedHint(
            visible = readout.vpnState == VpnState.Disconnected,
            modifier = Modifier.align(Alignment.TopCenter),
        )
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
private fun StatusStack(
    readout: StatusReadout,
    onToggleHideAddresses: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TimerBlock(readout)
        ExitIpBlock(readout, onToggleHideAddresses)
        TrafficBlock(readout.vpnState)
        DisconnectedHint(visible = readout.vpnState == VpnState.Disconnected)
    }
}

/**
 * The connection clock, trailed by the tunnel ping. Baseline-aligned so the
 * smaller ping sits on the clock's baseline instead of centring against its
 * taller line box.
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
            val tunnelPing by rememberTunnelPing(readout.phase)
            Row(
                // Tighter than it looks: PingLine leads with its own
                // middot separator, so this gap is only the space
                // before the dot, not the whole visual gutter.
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = formatTime(readout.connectionSeconds),
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.alignByBaseline(),
                )
                PingLine(
                    result = tunnelPing,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
    }

    // Public IP + country (proxy exit). Pinned ~44dp below the
    // timer; appears only after the lookup succeeds.
}

/** The proxy's exit IP and country, pinned below the timer; tapping the IP masks it. */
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
            visible = readout.ipInfo != null && isConnectedOrDisconnecting,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            readout.ipInfo?.let { info ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // Tapping the value toggles the same persisted
                    // setting the sheet's eye button drives, rather
                    // than a separate temporary peek — one piece of
                    // state, two ways to reach it.
                    Text(
                        text = if (readout.hideAddresses) maskAddress(info.ip) else info.ip,
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    onClickLabel = revealLabel,
                                    role = Role.Button,
                                    onClick = onToggleHideAddresses,
                                )
                                // Widens the tap target past the
                                // glyph box without moving the text.
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                    info.country?.let { country ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            info.flagEmoji?.let { flag ->
                                Text(
                                    text = flag,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            Text(
                                text = country,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }

    // Traffic — pinned at a fixed position regardless of whether
    // the IP block is visible. Rates reset to zero in
    // rememberTrafficRates when not Connected.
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
