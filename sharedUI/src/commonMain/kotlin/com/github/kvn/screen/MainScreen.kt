package com.github.kvn.screen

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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.composeunstyled.DragIndication
import com.composeunstyled.Scrim
import com.composeunstyled.Sheet
import com.composeunstyled.SheetDetent
import com.composeunstyled.UnstyledModalBottomSheet
import com.composeunstyled.rememberModalBottomSheetState
import com.github.kvn.component.CustomDnsInput
import com.github.kvn.component.FormField
import com.github.kvn.component.LabelledDropdown
import com.github.kvn.component.LatencyBadge
import com.github.kvn.component.LogsButton
import com.github.kvn.component.NodeSelector
import com.github.kvn.component.PingLine
import com.github.kvn.component.PowerButton
import com.github.kvn.component.TrafficDirection
import com.github.kvn.component.TrafficLine
import com.github.kvn.component.rememberTrafficRates
import com.github.kvn.component.rememberTunnelPing
import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.LatencyResult
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.maskAddress
import com.github.kvn.latency.sortedByLatency
import com.github.kvn.net.PublicIpInfo
import com.github.kvn.net.PublicIpInfoFetcher
import com.github.kvn.theme.VpnGreenGlow
import com.github.kvn.theme.VpnOrange
import com.github.kvn.theme.VpnOrangeGlow
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.VpnViewModel
import com.github.kvn.viewmodel.configOrNull
import com.github.kvn.viewmodel.displayNameMasked
import com.github.kvn.viewmodel.removedProtocolReason
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.connected
import kvn.sharedui.generated.resources.connecting
import kvn.sharedui.generated.resources.delete
import kvn.sharedui.generated.resources.disconnected
import kvn.sharedui.generated.resources.disconnecting
import kvn.sharedui.generated.resources.dns_custom_label
import kvn.sharedui.generated.resources.dns_doh_path_hint
import kvn.sharedui.generated.resources.dns_hint
import kvn.sharedui.generated.resources.dns_ip_hint
import kvn.sharedui.generated.resources.dns_ip_supporting
import kvn.sharedui.generated.resources.dns_port_hint
import kvn.sharedui.generated.resources.dns_port_supporting
import kvn.sharedui.generated.resources.dns_tls_name_hint
import kvn.sharedui.generated.resources.dns_tls_name_supporting
import kvn.sharedui.generated.resources.dns_type_hint
import kvn.sharedui.generated.resources.doh_label
import kvn.sharedui.generated.resources.edit
import kvn.sharedui.generated.resources.error
import kvn.sharedui.generated.resources.hide_addresses
import kvn.sharedui.generated.resources.ic_check
import kvn.sharedui.generated.resources.ic_delete
import kvn.sharedui.generated.resources.ic_edit
import kvn.sharedui.generated.resources.ic_refresh
import kvn.sharedui.generated.resources.ic_swap_vert
import kvn.sharedui.generated.resources.ic_visibility
import kvn.sharedui.generated.resources.ic_visibility_off
import kvn.sharedui.generated.resources.no_servers
import kvn.sharedui.generated.resources.notification_permission_denied
import kvn.sharedui.generated.resources.refresh_latency
import kvn.sharedui.generated.resources.select_server
import kvn.sharedui.generated.resources.select_server_first
import kvn.sharedui.generated.resources.show_addresses
import kvn.sharedui.generated.resources.sort_by_latency
import kvn.sharedui.generated.resources.switch_action
import kvn.sharedui.generated.resources.switch_to_config
import kvn.sharedui.generated.resources.tap_to_connect
import kvn.sharedui.generated.resources.vpn_error
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource
import kotlin.time.Duration.Companion.seconds

/**
 * Backoff for the exit-IP lookup, doubling from the first to the second on
 * each failure. The floor is short because the common case is a tunnel that
 * needs a second or two more; the ceiling keeps a tunnel that never carries
 * traffic from polling ipwho.is into a rate limit.
 */
private val IP_LOOKUP_INITIAL_BACKOFF = 3.seconds
private val IP_LOOKUP_MAX_BACKOFF = 30.seconds

@Composable
fun MainScreen(
    viewModel: VpnViewModel,
    vpnController: VpnController,
    onAddConfig: () -> Unit,
    onEditConfig: (String) -> Unit,
    onOpenLogs: () -> Unit,
) {
    val vpnState by vpnController.state.collectAsState()
    val selectedConfig by viewModel.selectedConfig.collectAsState()
    val configs by viewModel.configs.collectAsState()
    val dnsChoice by viewModel.dnsChoice.collectAsState()
    val latencyByConfigId by viewModel.latencyByConfigId.collectAsState()
    val sortByLatency by viewModel.sortByLatency.collectAsState()
    val hideAddresses by viewModel.hideAddresses.collectAsState()
    val displayedConfigs =
        remember(configs, latencyByConfigId, sortByLatency) {
            if (sortByLatency) configs.sortedByLatency(latencyByConfigId) else configs
        }
    val canRefreshLatency = vpnState is VpnState.Disconnected || vpnState is VpnState.Error

    // VpnState.Connected carries cumulative byte counters that the engine
    // refreshes about once a second, so the state object itself is a moving
    // target. Anything that only cares *which* phase the tunnel is in keys off
    // this instead — see the KDoc on ConnectionPhase for what keying on the
    // whole state used to cost.
    val phase = vpnState.phase

    // Tick once a second while connected; reset when fully disconnected. Held in
    // Compose state because the VpnController surface only exposes coarse VpnState
    // — and the timer is presentation-only.
    val connectionSeconds by produceState(0L, phase) {
        when (phase) {
            ConnectionPhase.Connected -> while (true) {
                delay(1.seconds)
                value += 1
            }
            ConnectionPhase.Disconnected -> value = 0L
            else -> { /* keep last value during Connecting / Disconnecting / Error */ }
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    var nodeSelectorHeightDp by remember { mutableStateOf(0.dp) }
    // Resolved here rather than at the call site: stringResource is composable
    // and the Text sits inside a lambda where reading it each pass is wasteful.
    val revealLabel =
        stringResource(if (hideAddresses) Res.string.show_addresses else Res.string.hide_addresses)
    val noConfigMessage = stringResource(Res.string.select_server_first)
    val notificationDeniedMessage = stringResource(Res.string.notification_permission_denied)

    val errorMessage =
        (vpnState as? VpnState.Error)?.let {
            stringResource(Res.string.vpn_error, it.reason)
        }
    LaunchedEffect(errorMessage) {
        if (errorMessage != null) snackbarHostState.showSnackbar(errorMessage)
    }

    // "Switch to <config>?" snackbar — surfaced by VM when the user picks a
    // different config in the bottom sheet while the tunnel is live. Action
    // tap = stop A → switch → start B; dismiss = selection stays on A.
    val pendingSwitch by viewModel.pendingSwitch.collectAsState()
    val switchActionLabel = stringResource(Res.string.switch_action)
    val pending = pendingSwitch
    val pendingSwitchMessage =
        if (pending != null) {
            stringResource(Res.string.switch_to_config, pending.displayName)
        } else {
            null
        }
    LaunchedEffect(pendingSwitchMessage) {
        val message = pendingSwitchMessage ?: return@LaunchedEffect
        val result =
            snackbarHostState.showSnackbar(
                message = message,
                actionLabel = switchActionLabel,
                duration = SnackbarDuration.Short,
            )
        when (result) {
            SnackbarResult.ActionPerformed -> viewModel.confirmSwitch()
            SnackbarResult.Dismissed -> viewModel.dismissPendingSwitch()
        }
    }

    // Non-fatal warnings from the controller — currently just the
    // POST_NOTIFICATIONS-denied message on Android (iOS never emits).
    LaunchedEffect(vpnController) {
        vpnController.warnings.collect { warning ->
            val message =
                when (warning) {
                    VpnWarning.NotificationPermissionDenied -> notificationDeniedMessage
                }
            snackbarHostState.showSnackbar(message)
        }
    }

    // Public IP / country, refreshed every time the tunnel comes up. Cleared on
    // teardown so a stale exit IP doesn't linger after disconnect.
    //
    // Retried with backoff rather than fetched once. The engine reports
    // Connected as soon as the tunnel is configured, which is before the first
    // packet completes a round trip — and an AmneziaWG handshake can take 15s+
    // to settle when random_trailers has to be renegotiated. A single attempt
    // at t=0 with a 5s timeout lost that race, and because PublicIpInfoFetcher
    // folds every failure into null, the field then stayed blank for the whole
    // session even once the tunnel came good.
    var ipInfo by remember { mutableStateOf<PublicIpInfo?>(null) }
    LaunchedEffect(phase) {
        when (phase) {
            ConnectionPhase.Connected -> {
                var backoff = IP_LOOKUP_INITIAL_BACKOFF
                while (true) {
                    val info = PublicIpInfoFetcher.fetch()
                    if (info != null) {
                        ipInfo = info
                        break
                    }
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(IP_LOOKUP_MAX_BACKOFF)
                }
            }
            ConnectionPhase.Disconnected -> ipInfo = null
            else -> { /* keep last value during Connecting / Disconnecting / Error */ }
        }
    }

    val surfaceColor = MaterialTheme.colorScheme.surface
    val backgroundBrush =
        remember(phase, surfaceColor) {
            Brush.verticalGradient(
                colors =
                    listOf(
                        surfaceColor,
                        when (phase) {
                            ConnectionPhase.Connected, ConnectionPhase.Disconnecting ->
                                VpnGreenGlow.copy(alpha = 0.08f)
                            ConnectionPhase.Connecting -> VpnOrangeGlow.copy(alpha = 0.04f)
                            else -> surfaceColor
                        },
                        surfaceColor,
                    ),
            )
        }

    val hazeState = remember { HazeState() }

    val scrimHazeStyle =
        HazeStyle(
            blurRadius = 18.dp,
            tints = listOf(HazeTint(Color(0xFFB8B5B0).copy(alpha = 0.32f))),
            noiseFactor = 0f,
        )

    val sheetState =
        rememberModalBottomSheetState(
            initialDetent = SheetDetent.Hidden,
            detents = listOf(SheetDetent.Hidden, SheetDetent.FullyExpanded),
        )

    Box(
        modifier = Modifier.fillMaxSize().hazeSource(hazeState),
    ) {
        // Background with haze source — fills the entire screen, including
        // under the status and nav bars, so the gradient + blur look seamless.
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(brush = backgroundBrush),
        )

        LogsButton(onClick = onOpenLogs, modifier = Modifier.align(Alignment.TopEnd))

        // Main content — pad away from status bar / nav bar so text and the
        // power button never sit under system UI. The NodeSelector handles its
        // own nav-bar inset internally so it can render its background flush
        // to the screen bottom.
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(60.dp))

            // Status text
            // Driven by the phase, not the state: the label only ever names the
            // phase, and VpnState.Connected(N₁,M₁) vs Connected(N₂,M₂) would
            // otherwise re-run this block — and blink the label — on every byte
            // update from the traffic poll.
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
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(Modifier.weight(1f))

            // Power button
            PowerButton(
                state = vpnState,
                onClick = {
                    when (vpnState) {
                        VpnState.Disconnected, is VpnState.Error -> {
                            val current = selectedConfig
                            if (current == null) {
                                coroutineScope.launch { snackbarHostState.showSnackbar(noConfigMessage) }
                            } else {
                                vpnController.start(current.shareLink, dnsChoice)
                            }
                        }
                        is VpnState.Connected -> vpnController.stop()
                        VpnState.Connecting, VpnState.Disconnecting -> Unit
                    }
                },
            )

            Spacer(Modifier.height(24.dp))

            // Fixed-height slot for the status block below the power button.
            // Reserving the space here — instead of letting the AnimatedVisibility
            // children grow and shrink the column — keeps the power button
            // from jumping every time the timer/IP/hint appears or disappears.
            //
            // The connected-info group (timer + IP) and the disconnected hint
            // overlay at TopCenter rather than stacking, so the hint doesn't
            // slide vertically as the timer/IP slots collapse during the
            // disconnect animation.
            val isConnectedOrDisconnecting =
                vpnState is VpnState.Connected || vpnState == VpnState.Disconnecting
            // 120dp of timer/IP/country, then two monospace traffic rows at
            // ~22dp each. The tunnel ping shares the timer's line rather than
            // claiming a third row of its own.
            Box(
                modifier = Modifier.height(180.dp).fillMaxWidth(),
            ) {
                // Each section is its own one-child Column pinned to TopCenter
                // at a fixed top offset, so visibility transitions on one
                // section don't shift the others. Earlier versions used a
                // single shared Column, which caused traffic to jump as
                // IP/country loaded.

                // Timer — anchored at the top, trailed by the tunnel ping.
                // Baseline-aligned so the smaller ping sits on the clock's
                // baseline instead of centring against its taller line box.
                Column(
                    modifier = Modifier.align(Alignment.TopCenter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AnimatedVisibility(
                        visible = isConnectedOrDisconnecting,
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                    ) {
                        val tunnelPing by rememberTunnelPing(phase)
                        Row(
                            // Tighter than it looks: PingLine leads with its own
                            // middot separator, so this gap is only the space
                            // before the dot, not the whole visual gutter.
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = formatTime(connectionSeconds),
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
                Column(
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 44.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AnimatedVisibility(
                        visible = ipInfo != null && isConnectedOrDisconnecting,
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                    ) {
                        ipInfo?.let { info ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                // Tapping the value toggles the same persisted
                                // setting the sheet's eye button drives, rather
                                // than a separate temporary peek — one piece of
                                // state, two ways to reach it.
                                Text(
                                    text = if (hideAddresses) maskAddress(info.ip) else info.ip,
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
                                                onClick = { viewModel.toggleHideAddresses() },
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
                Column(
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 120.dp),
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
                DisconnectedHint(
                    visible = vpnState == VpnState.Disconnected,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }

            Spacer(Modifier.weight(1f))
        }

        // Snackbar above the node selector. Lift = node selector's measured
        // height (which already includes the platform's bottom inset) + 8dp
        // gap, so the snackbar always clears the home indicator on iOS and
        // the gesture bar on Android without a hardcoded inset estimate.
        SnackbarHost(
            hostState = snackbarHostState,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = nodeSelectorHeightDp + 8.dp),
        )

        // Node selector pinned to bottom — blurred background via haze
        NodeSelector(
            selectedConfig = selectedConfig,
            vpnState = vpnState,
            hideAddresses = hideAddresses,
            onNodeClick = { sheetState.targetDetent = SheetDetent.FullyExpanded },
            onAddClick = onAddConfig,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { size ->
                        nodeSelectorHeightDp = with(density) { size.height.toDp() }
                    },
        )

        // Config list bottom sheet
        UnstyledModalBottomSheet(
            state = sheetState,
            overlay = {
                Scrim(
                    modifier = Modifier.hazeEffect(hazeState, style = scrimHazeStyle),
                    scrimColor = Color.Transparent,
                    enter = fadeIn(),
                    exit = fadeOut(),
                )
            },
        ) {
            Sheet(
                modifier = Modifier.fillMaxWidth(),
            ) {
                val sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .shadow(elevation = 24.dp, shape = sheetShape, clip = false)
                            .background(MaterialTheme.colorScheme.surfaceContainerLow, sheetShape)
                            .padding(top = 12.dp),
                ) {
                    // Drag handle
                    DragIndication(
                        modifier =
                            Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(width = 40.dp, height = 4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)),
                    )

                    Spacer(Modifier.height(16.dp))

                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(Res.string.select_server),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                        IconButton(
                            onClick = { viewModel.refreshLatency() },
                            enabled = canRefreshLatency,
                        ) {
                            Icon(
                                imageVector = vectorResource(Res.drawable.ic_refresh),
                                contentDescription = stringResource(Res.string.refresh_latency),
                            )
                        }
                        IconButton(onClick = { viewModel.toggleHideAddresses() }) {
                            Icon(
                                imageVector =
                                    vectorResource(
                                        if (hideAddresses) {
                                            Res.drawable.ic_visibility_off
                                        } else {
                                            Res.drawable.ic_visibility
                                        },
                                    ),
                                contentDescription =
                                    stringResource(
                                        if (hideAddresses) {
                                            Res.string.show_addresses
                                        } else {
                                            Res.string.hide_addresses
                                        },
                                    ),
                                tint =
                                    if (hideAddresses) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                            )
                        }
                        IconButton(onClick = { viewModel.toggleSortByLatency() }) {
                            Icon(
                                imageVector = vectorResource(Res.drawable.ic_swap_vert),
                                contentDescription = stringResource(Res.string.sort_by_latency),
                                tint =
                                    if (sortByLatency) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    if (configs.isEmpty()) {
                        Text(
                            text = stringResource(Res.string.no_servers),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier
                                    .padding(horizontal = 24.dp, vertical = 32.dp)
                                    .fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            itemsIndexed(
                                items = displayedConfigs,
                                key = { _, config -> config.id },
                            ) { _, config ->
                                ConfigListItem(
                                    config = config,
                                    isSelected = config.id == selectedConfig?.id,
                                    hideAddresses = hideAddresses,
                                    latency = latencyByConfigId[config.id] ?: LatencyResult.NotMeasured,
                                    actions =
                                        ConfigRowActions(
                                            onSelect = {
                                                viewModel.selectConfig(config.id)
                                                sheetState.targetDetent = SheetDetent.Hidden
                                            },
                                            onEdit = {
                                                sheetState.targetDetent = SheetDetent.Hidden
                                                onEditConfig(config.id)
                                            },
                                            onDelete = { viewModel.deleteConfig(config.id) },
                                        ),
                                )
                            }
                        }
                    }

                    // DNS provider selector
                    DnsChoiceSelector(
                        current = dnsChoice,
                        onSelect = { viewModel.setDnsChoice(it) },
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )

                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun DnsChoiceSelector(
    current: DnsChoice,
    onSelect: (DnsChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    // The draft survives invalid intermediate states; `current` only moves
    // when the draft validates, so the previous choice stays active.
    var customInput by
        remember {
            mutableStateOf(
                (current as? DnsChoice.Custom)?.let { CustomDnsInput.fromCustom(it) }
                    ?: CustomDnsInput(),
            )
        }
    var customMode by remember { mutableStateOf(current is DnsChoice.Custom) }

    // External-Custom → draft only: when `current` becomes a Custom choice
    // the draft doesn't already reflect (e.g. restored from storage after
    // this composable's own state was reset), resync the draft to it. Never
    // fires the other direction — a draft that doesn't yet validate while a
    // Preset is still active is the normal mid-edit state and must not be
    // clobbered.
    LaunchedEffect(current) {
        val custom = current as? DnsChoice.Custom
        if (custom != null && custom != customInput.toCustomOrNull()) {
            customInput = CustomDnsInput.fromCustom(custom)
            customMode = true
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 12.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        DnsChoiceDropdown(
            state = DnsChoiceMenuState(current, customMode),
            expanded = expanded,
            onExpandedChange = { expanded = it },
            onSelectPreset = { provider ->
                customMode = false
                onSelect(DnsChoice.Preset(provider))
                expanded = false
            },
            onSelectCustom = {
                customMode = true
                // Apply immediately when the draft already validates
                // (re-selecting a stored custom); otherwise the previous
                // choice stays active until it does.
                customInput.toCustomOrNull()?.let(onSelect)
                expanded = false
            },
        )
        if (customMode) {
            CustomDnsFields(
                input = customInput,
                onInputChange = { next ->
                    customInput = next
                    next.toCustomOrNull()?.let(onSelect)
                },
            )
        }
    }
}

/** The dropdown's current label + whether the custom entry is the active mode. */
private data class DnsChoiceMenuState(
    val current: DnsChoice,
    val customMode: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DnsChoiceDropdown(
    state: DnsChoiceMenuState,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectPreset: (DnsProvider) -> Unit,
    onSelectCustom: () -> Unit,
) {
    val (current, customMode) = state
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = onExpandedChange,
    ) {
        OutlinedTextField(
            value =
                when {
                    customMode -> stringResource(Res.string.dns_custom_label)
                    current is DnsChoice.Preset -> current.provider.label
                    else -> stringResource(Res.string.dns_custom_label)
                },
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(Res.string.dns_hint)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            shape = RoundedCornerShape(12.dp),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
        ) {
            DnsProvider.entries.forEach { provider ->
                DnsProviderMenuItem(
                    provider = provider,
                    selected = !customMode && current == DnsChoice.Preset(provider),
                    onClick = { onSelectPreset(provider) },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.dns_custom_label)) },
                onClick = onSelectCustom,
                trailingIcon =
                    if (customMode) {
                        {
                            Icon(
                                imageVector = vectorResource(Res.drawable.ic_check),
                                contentDescription = null,
                                tint = VpnOrange,
                            )
                        }
                    } else {
                        null
                    },
            )
        }
    }
}

@Composable
private fun DnsProviderMenuItem(
    provider: DnsProvider,
    selected: Boolean,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = {
            Column {
                Text(provider.label)
                if (provider.dohUrl.isNotEmpty()) {
                    Text(
                        text = stringResource(Res.string.doh_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        onClick = onClick,
        trailingIcon =
            if (selected) {
                {
                    Icon(
                        imageVector = vectorResource(Res.drawable.ic_check),
                        contentDescription = null,
                        tint = VpnOrange,
                    )
                }
            } else {
                null
            },
    )
}

@Composable
private fun CustomDnsFields(
    input: CustomDnsInput,
    onInputChange: (CustomDnsInput) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LabelledDropdown(
            label = stringResource(Res.string.dns_type_hint),
            value = input.type.label,
            options = CustomDnsType.entries.map { it to it.label },
            onSelect = { onInputChange(input.copy(type = it)) },
        )
        FormField(
            value = input.ip,
            onValueChange = { onInputChange(input.copy(ip = it)) },
            label = stringResource(Res.string.dns_ip_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(Res.string.dns_ip_supporting),
        )
        FormField(
            value = input.port,
            onValueChange = { next -> onInputChange(input.copy(port = next.filter { it.isDigit() })) },
            label = stringResource(Res.string.dns_port_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(Res.string.dns_port_supporting, input.type.defaultPort.toString()),
        )
        if (input.type != CustomDnsType.PLAIN) {
            FormField(
                value = input.tlsName,
                onValueChange = { onInputChange(input.copy(tlsName = it)) },
                label = stringResource(Res.string.dns_tls_name_hint),
                modifier = Modifier.fillMaxWidth(),
                supporting = stringResource(Res.string.dns_tls_name_supporting),
            )
        }
        if (input.type == CustomDnsType.DOH) {
            FormField(
                value = input.dohPath,
                onValueChange = { onInputChange(input.copy(dohPath = it)) },
                label = stringResource(Res.string.dns_doh_path_hint),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** The three row actions, bundled so the row keeps a readable signature. */
private data class ConfigRowActions(
    val onSelect: () -> Unit,
    val onEdit: () -> Unit,
    val onDelete: () -> Unit,
)

@Composable
private fun ConfigListItem(
    config: SavedConfig,
    isSelected: Boolean,
    hideAddresses: Boolean,
    latency: LatencyResult,
    actions: ConfigRowActions,
) {
    // parseShareLink does real work — base64, regex, string splitting. Left
    // unremembered it ran for every visible row on every recomposition of the
    // list, which includes every latency update and every selection change.
    val subtitle =
        remember(config.shareLink, hideAddresses) {
            config.configOrNull()?.let {
                val endpoint = "${it.host}:${it.port}"
                if (hideAddresses) maskAddress(endpoint) else endpoint
            }
                ?: config.removedProtocolReason()
                // The raw link is the last resort for an unparseable entry, and
                // it embeds credentials as well as the host — never show it
                // while addresses are meant to be hidden.
                ?: if (hideAddresses) maskAddress(config.shareLink) else config.shareLink
        }
    val name = remember(config, hideAddresses) { config.displayNameMasked(hideAddresses) }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = actions.onSelect)
                .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SelectionIndicator(isSelected = isSelected)

        ConfigLabels(
            name = name,
            subtitle = subtitle,
            isSelected = isSelected,
            modifier = Modifier.weight(1f),
        )

        LatencyBadge(result = latency)

        IconButton(onClick = actions.onEdit, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_edit),
                contentDescription = stringResource(Res.string.edit),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp),
            )
        }

        IconButton(onClick = actions.onDelete, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_delete),
                contentDescription = stringResource(Res.string.delete),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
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
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return "${hours.toString().padStart(2, '0')}:" +
        "${minutes.toString().padStart(2, '0')}:" +
        seconds.toString().padStart(2, '0')
}

/**
 * [VpnState] with the payload stripped: the phase the tunnel is in, without the
 * byte counters that change every second while connected.
 *
 * Effects that only care about the phase must key on this. Keying on the whole
 * VpnState meant every traffic update cancelled and restarted them, which
 * re-ran the public-IP lookup once a second and left the connection timer's
 * `delay(1.seconds)` permanently cancelled before it could complete.
 */
internal enum class ConnectionPhase {
    Disconnected,
    Connecting,
    Connected,
    Disconnecting,
    Failed,
}

internal val VpnState.phase: ConnectionPhase
    get() =
        when (this) {
            VpnState.Disconnected -> ConnectionPhase.Disconnected
            VpnState.Connecting -> ConnectionPhase.Connecting
            is VpnState.Connected -> ConnectionPhase.Connected
            VpnState.Disconnecting -> ConnectionPhase.Disconnecting
            is VpnState.Error -> ConnectionPhase.Failed
        }

/** Orange check when selected, a neutral dot otherwise; the two cross-fade. */
@Composable
private fun SelectionIndicator(isSelected: Boolean) {
    AnimatedVisibility(
        visible = isSelected,
        enter = scaleIn(spring(dampingRatio = 0.6f)) + fadeIn(),
        exit = scaleOut() + fadeOut(),
    ) {
        Box(
            modifier =
                Modifier
                    .size(24.dp)
                    .background(VpnOrange, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_check),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }

    AnimatedVisibility(
        visible = !isSelected,
        enter = scaleIn() + fadeIn(),
        exit = scaleOut() + fadeOut(),
    ) {
        Box(
            modifier =
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}

/** Node name over its endpoint; the name bolds when the row is selected. */
@Composable
private fun ConfigLabels(
    name: String,
    subtitle: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Box {
            // Reserves width of the bold variant so selection toggle doesn't reflow the row.
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.alpha(0f),
            )
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
