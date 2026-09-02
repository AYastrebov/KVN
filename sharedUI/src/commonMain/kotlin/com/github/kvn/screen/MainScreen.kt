package com.github.kvn.screen

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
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
import androidx.compose.ui.unit.dp
import com.composeunstyled.DragIndication
import com.composeunstyled.ModalBottomSheetState
import com.composeunstyled.Scrim
import com.composeunstyled.Sheet
import com.composeunstyled.SheetDetent
import com.composeunstyled.UnstyledModalBottomSheet
import com.composeunstyled.rememberModalBottomSheetState
import com.github.kvn.component.NodeSelector
import com.github.kvn.component.ServerListActions
import com.github.kvn.component.ServerListControls
import com.github.kvn.component.ServerListPanel
import com.github.kvn.component.ServerListState
import com.github.kvn.component.SettingsButton
import com.github.kvn.component.StatusPane
import com.github.kvn.component.StatusReadout
import com.github.kvn.engine.VpnState
import com.github.kvn.latency.sortedByLatency
import com.github.kvn.layout.LayoutMode
import com.github.kvn.layout.WidthMode
import com.github.kvn.layout.rememberLayoutMode
import com.github.kvn.net.PublicIpInfo
import com.github.kvn.net.PublicIpInfoFetcher
import com.github.kvn.theme.VpnGreenGlow
import com.github.kvn.theme.VpnOrangeGlow
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.VpnViewModel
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
import kvn.sharedui.generated.resources.notification_permission_denied
import kvn.sharedui.generated.resources.select_server_first
import kvn.sharedui.generated.resources.switch_action
import kvn.sharedui.generated.resources.switch_to_config
import kvn.sharedui.generated.resources.vpn_error
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.seconds

/**
 * Backoff for the exit-IP lookup, doubling from the first to the second on
 * each failure. The floor is short because the common case is a tunnel that
 * needs a second or two more; the ceiling keeps a tunnel that never carries
 * traffic from polling ipwho.is into a rate limit.
 */
private val IP_LOOKUP_INITIAL_BACKOFF = 3.seconds
private val IP_LOOKUP_MAX_BACKOFF = 30.seconds

/**
 * The server pane's width at wide widths. 420 dp is what its header needs to
 * fit the title beside four icon buttons, and what a row needs before the
 * server name wraps mid-word.
 */
private val WIDE_PANE_WIDTH = 420.dp

/** What the status pane keeps: the 220 dp power button and its side padding. */
private val STATUS_PANE_MIN_WIDTH = 280.dp
private val WIDE_PANE_SHAPE = RoundedCornerShape(24.dp)

@Composable
fun MainScreen(
    viewModel: VpnViewModel,
    vpnController: VpnController,
    onAddConfig: () -> Unit,
    onEditConfig: (String) -> Unit,
    onOpenSettings: () -> Unit,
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
    val serverListState =
        ServerListState(
            configs = displayedConfigs,
            selectedConfigId = selectedConfig?.id,
            latencyByConfigId = latencyByConfigId,
            hideAddresses = hideAddresses,
            sortByLatency = sortByLatency,
            canRefreshLatency = canRefreshLatency,
        )
    val serverListControls =
        ServerListControls(
            onAdd = onAddConfig,
            onRefreshLatency = viewModel::refreshLatency,
            onToggleHideAddresses = viewModel::toggleHideAddresses,
            onToggleSortByLatency = viewModel::toggleSortByLatency,
        )

    // VpnState.Connected carries cumulative byte counters that the engine
    // refreshes about once a second, so the state object itself is a moving
    // target. Anything that only cares *which* phase the tunnel is in keys off
    // this instead — see the KDoc on ConnectionPhase for what keying on the
    // whole state used to cost.
    val phase = vpnState.phase

    val connectionSeconds by rememberConnectionSeconds(phase)

    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val noConfigMessage = stringResource(Res.string.select_server_first)
    val notificationDeniedMessage = stringResource(Res.string.notification_permission_denied)

    MainScreenSnackbars(
        viewModel = viewModel,
        vpnController = vpnController,
        vpnState = vpnState,
        snackbarHostState = snackbarHostState,
    )

    val ipInfo by rememberExitIpInfo(phase)

    val backgroundBrush = rememberBackgroundBrush(phase)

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

    val layoutMode = rememberLayoutMode()

    // A sheet left open before rotating into the wide layout would reappear,
    // still expanded, on rotating back — over a screen whose list has since
    // been a pane. Hide it whenever the pane takes over.
    LaunchedEffect(layoutMode.width) {
        if (layoutMode.width == WidthMode.Wide) sheetState.targetDetent = SheetDetent.Hidden
    }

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

        val onPowerClick: () -> Unit = {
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
        }

        val shell =
            MainShell(
                onOpenSettings = onOpenSettings,
                readout =
                    StatusReadout(
                        vpnState = vpnState,
                        phase = phase,
                        connectionSeconds = connectionSeconds,
                        ipInfo = ipInfo,
                        hideAddresses = hideAddresses,
                    ),
                layoutMode = layoutMode,
                snackbarHostState = snackbarHostState,
                onPowerClick = onPowerClick,
                onToggleHideAddresses = viewModel::toggleHideAddresses,
            )

        val panel: @Composable () -> Unit = {
            ServerListPanel(
                state = serverListState,
                actions =
                    ServerListActions(
                        onSelect = { id ->
                            viewModel.selectConfig(id)
                            sheetState.targetDetent = SheetDetent.Hidden
                        },
                        onEdit = { id ->
                            sheetState.targetDetent = SheetDetent.Hidden
                            onEditConfig(id)
                        },
                        onDelete = viewModel::deleteConfig,
                    ),
                controls = serverListControls,
                showAddButton = layoutMode.width == WidthMode.Wide,
            )
        }

        when (layoutMode.width) {
            WidthMode.Compact ->
                CompactShell(
                    shell = shell,
                    selectedConfig = selectedConfig,
                    onAddConfig = onAddConfig,
                    onOpenSheet = { sheetState.targetDetent = SheetDetent.FullyExpanded },
                    sheet = {
                        ServerSheet(
                            sheetState = sheetState,
                            hazeState = hazeState,
                            scrimHazeStyle = scrimHazeStyle,
                            panel = panel,
                        )
                    },
                )
            WidthMode.Wide -> WideShell(shell = shell, panel = panel)
        }
    }
}

/**
 * The parts of [MainScreen] both shells draw, bundled so each shell keeps a
 * readable signature.
 */
private class MainShell(
    val readout: StatusReadout,
    val onOpenSettings: () -> Unit,
    val layoutMode: LayoutMode,
    val snackbarHostState: SnackbarHostState,
    val onPowerClick: () -> Unit,
    val onToggleHideAddresses: () -> Unit,
)

/**
 * Phone portrait: status column filling the screen, snackbar and node bar
 * pinned to the bottom, and the server list behind a modal sheet.
 */
@Composable
private fun BoxScope.CompactShell(
    shell: MainShell,
    selectedConfig: SavedConfig?,
    onAddConfig: () -> Unit,
    onOpenSheet: () -> Unit,
    sheet: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    var nodeSelectorHeightDp by remember { mutableStateOf(0.dp) }

    SettingsButton(onClick = shell.onOpenSettings, modifier = Modifier.align(Alignment.TopStart))

    // Main content — pad away from status bar / nav bar so text and the power
    // button never sit under system UI. The NodeSelector handles its own
    // nav-bar inset internally so it can render its background flush to the
    // screen bottom.
    StatusPane(
        readout = shell.readout,
        heightMode = shell.layoutMode.height,
        onPowerClick = shell.onPowerClick,
        onToggleHideAddresses = shell.onToggleHideAddresses,
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 24.dp),
    )

    // Snackbar above the node selector. Lift = node selector's measured height
    // (which already includes the platform's bottom inset) + 8dp gap, so the
    // snackbar always clears the home indicator on iOS and the gesture bar on
    // Android without a hardcoded inset estimate.
    SnackbarHost(
        hostState = shell.snackbarHostState,
        modifier =
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = nodeSelectorHeightDp + 8.dp),
    )

    // Node selector pinned to bottom — blurred background via haze
    NodeSelector(
        selectedConfig = selectedConfig,
        vpnState = shell.readout.vpnState,
        hideAddresses = shell.readout.hideAddresses,
        onNodeClick = onOpenSheet,
        onAddClick = onAddConfig,
        modifier =
            Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { size ->
                    nodeSelectorHeightDp = with(density) { size.height.toDp() }
                },
    )

    sheet()
}

/** The compact shell's server list: the panel in a modal bottom sheet. */
@Composable
private fun ServerSheet(
    sheetState: ModalBottomSheetState,
    hazeState: HazeState,
    scrimHazeStyle: HazeStyle,
    panel: @Composable () -> Unit,
) {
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

                panel()

                // The host's inset, not the panel's: clears the gesture bar.
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/**
 * Wide window — landscape phone, tablet, open foldable: the status pane on the
 * left, the server list as a permanent pane on the right.
 *
 * The node bar and the sheet are not composed at all. The bar's server name and
 * protocol are on the selected list row, and its status dot duplicates the power
 * button and phase label beside it, so nothing it carried is lost; its add
 * button moves into the panel header.
 */
@Composable
private fun WideShell(
    shell: MainShell,
    panel: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // Component-relative, so BoxWithConstraints rather than the window size
        // class: the pane wants its full 420 dp and yields only what the status
        // pane needs. A plain fraction gave a 700 dp foldable a 350 dp pane,
        // narrow enough to wrap server names mid-word.
        val paneWidth = minOf(WIDE_PANE_WIDTH, maxWidth - STATUS_PANE_MIN_WIDTH)
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                // Top-left, not top-right: the right corner belongs to the
                // server pane here, and to the node bar's add button in the
                // compact shell.
                SettingsButton(
                    onClick = shell.onOpenSettings,
                    modifier = Modifier.align(Alignment.TopStart),
                )
                StatusPane(
                    readout = shell.readout,
                    heightMode = shell.layoutMode.height,
                    onPowerClick = shell.onPowerClick,
                    onToggleHideAddresses = shell.onToggleHideAddresses,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
                )
                SnackbarHost(
                    hostState = shell.snackbarHostState,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                )
            }
            Column(
                modifier =
                    Modifier
                        .fillMaxHeight()
                        .width(paneWidth)
                        .padding(top = 16.dp, end = 16.dp, bottom = 16.dp)
                        .shadow(elevation = 24.dp, shape = WIDE_PANE_SHAPE, clip = false)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, WIDE_PANE_SHAPE)
                        .padding(top = 16.dp),
            ) {
                panel()
            }
        }
    }
}

/**
 * Seconds since the tunnel came up, ticking once a second while connected and
 * resetting when it goes fully down.
 *
 * Held in Compose state because the VpnController surface only exposes the
 * coarse VpnState, and the timer is presentation-only.
 */
@Composable
private fun rememberConnectionSeconds(phase: ConnectionPhase): State<Long> =
    produceState(0L, phase) {
        when (phase) {
            ConnectionPhase.Connected -> while (true) {
                delay(1.seconds)
                value += 1
            }
            ConnectionPhase.Disconnected -> value = 0L
            else -> { /* keep last value during Connecting / Disconnecting / Error */ }
        }
    }

/**
 * The proxy's exit IP and country, refreshed every time the tunnel comes up and
 * cleared on teardown so a stale exit IP does not linger after disconnect.
 *
 * Retried with backoff rather than fetched once. The engine reports Connected as
 * soon as the tunnel is configured, which is before the first packet completes a
 * round trip — and an AmneziaWG handshake can take 15s+ to settle when
 * random_trailers has to be renegotiated. A single attempt at t=0 with a 5s
 * timeout lost that race, and because PublicIpInfoFetcher folds every failure
 * into null, the field then stayed blank for the whole session even once the
 * tunnel came good.
 */
@Composable
private fun rememberExitIpInfo(phase: ConnectionPhase): State<PublicIpInfo?> =
    produceState<PublicIpInfo?>(null, phase) {
        when (phase) {
            ConnectionPhase.Connected -> {
                var backoff = IP_LOOKUP_INITIAL_BACKOFF
                while (true) {
                    val info = PublicIpInfoFetcher.fetch()
                    if (info != null) {
                        value = info
                        break
                    }
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(IP_LOOKUP_MAX_BACKOFF)
                }
            }
            ConnectionPhase.Disconnected -> value = null
            else -> { /* keep last value during Connecting / Disconnecting / Error */ }
        }
    }

/** The screen's backdrop: a vertical gradient tinted by the tunnel's phase. */
@Composable
private fun rememberBackgroundBrush(phase: ConnectionPhase): Brush {
    val surfaceColor = MaterialTheme.colorScheme.surface
    return remember(phase, surfaceColor) {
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
}

/**
 * Every message the main screen can raise: a tunnel error, the "switch to
 * <config>?" confirmation, and the controller's non-fatal warnings.
 */
@Composable
private fun MainScreenSnackbars(
    viewModel: VpnViewModel,
    vpnController: VpnController,
    vpnState: VpnState,
    snackbarHostState: SnackbarHostState,
) {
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
