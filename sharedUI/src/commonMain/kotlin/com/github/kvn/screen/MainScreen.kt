package com.github.kvn.screen

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import com.github.kvn.component.LocalTunnelChecks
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
import com.github.kvn.layout.rememberLayoutMode
import com.github.kvn.net.PublicIpInfo
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.VpnViewModel
import com.github.kvn.viewmodel.displayNameMasked
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import com.github.kvn.vpn.localizedReason
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.cancel
import kvn.sharedui.generated.resources.delete
import kvn.sharedui.generated.resources.delete_config_message
import kvn.sharedui.generated.resources.delete_config_message_connected
import kvn.sharedui.generated.resources.delete_config_title
import kvn.sharedui.generated.resources.device_release_unconfirmed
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

/** The pane's hairline. Thin enough to read as an edge, not as a frame. */
private val PANEL_BORDER_WIDTH = 1.dp

/** Long enough to read as one screen changing shape, short enough to stay out of the way. */
private const val SHELL_SWAP_MILLIS = 220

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
    val latencyEnabled by viewModel.probeLatency.collectAsState()
    // Keyed on what it holds rather than rebuilt: the bundle carries a List and
    // a Map, so Compose treats it as unstable and compares it by instance. A
    // fresh one every pass therefore re-runs the whole panel on each of the
    // traffic counters' once-a-second updates, none of which touch the list.
    val serverListState =
        remember(
            displayedConfigs,
            selectedConfig?.id,
            latencyByConfigId,
            hideAddresses,
            sortByLatency,
            canRefreshLatency,
            latencyEnabled,
        ) {
            ServerListState(
                configs = displayedConfigs,
                selectedConfigId = selectedConfig?.id,
                latencyByConfigId = latencyByConfigId,
                hideAddresses = hideAddresses,
                sortByLatency = sortByLatency,
                canRefreshLatency = canRefreshLatency,
                latencyEnabled = latencyEnabled,
            )
        }
    // Remembered, not rebuilt: the wrapper holds nothing that changes, and a
    // fresh instance every pass is reference-unequal, which under strong
    // skipping re-runs the whole panel — header icons and every visible row —
    // on each of the traffic counters' once-a-second updates.
    val serverListControls =
        remember(viewModel, onAddConfig) {
            ServerListControls(
                onAdd = onAddConfig,
                onRefreshLatency = viewModel::refreshLatency,
                onToggleHideAddresses = viewModel::toggleHideAddresses,
                onToggleSortByLatency = viewModel::toggleSortByLatency,
            )
        }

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
        HazeBlurStyle {
            blurRadius(18.dp)
            noiseFactor(0f)
            colorEffects(listOf(HazeColorEffect.tint(Color(0xFFB8B5B0).copy(alpha = 0.32f))))
        }

    val sheetState =
        rememberModalBottomSheetState(
            initialDetent = SheetDetent.Hidden,
            detents = listOf(SheetDetent.Hidden, SheetDetent.FullyExpanded),
        )

    val layoutMode = rememberLayoutMode()

    var pendingDelete by remember { mutableStateOf<SavedConfig?>(null) }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().hazeSource(hazeState),
    ) {
        // Measured inside the insets: a phone in landscape can spend 90 dp of
        // its width on a cutout and a nav bar, and a split sized from the raw
        // window width would hand the status pane less than it asked for.
        val twoPane = fitsTwoPane(maxWidth - horizontalInsets(), layoutMode, LocalDensity.current.fontScale)

        // A sheet left open before rotating into the two-pane layout would
        // reappear, still expanded, on rotating back — over a screen whose list
        // has since been a pane. Hide it whenever the pane takes over.
        LaunchedEffect(twoPane) {
            if (twoPane) sheetState.targetDetent = SheetDetent.Hidden
        }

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

        // Remembered for the same reason as the controls above — and the sheet
        // is dismissed from here in both layouts, since the wide pane has no
        // sheet to dismiss and hiding a hidden sheet is a no-op.
        val serverListActions =
            remember(viewModel, onEditConfig, sheetState) {
                ServerListActions(
                    onSelect = { id ->
                        viewModel.selectConfig(id)
                        sheetState.targetDetent = SheetDetent.Hidden
                    },
                    onEdit = { id ->
                        sheetState.targetDetent = SheetDetent.Hidden
                        onEditConfig(id)
                    },
                    // Asks first. Deleting the active server also tears down a
                    // live tunnel, and switching servers already confirms —
                    // the more destructive of the two should not be the one
                    // that goes through on a single mis-tap.
                    onDelete = { id -> pendingDelete = viewModel.configs.value.firstOrNull { it.id == id } },
                )
            }

        val panel: @Composable () -> Unit = {
            ServerListPanel(
                state = serverListState,
                actions = serverListActions,
                controls = serverListControls,
                showAddButton = twoPane,
            )
        }

        // Crossfaded rather than swapped. Rotating a phone is the one gesture
        // this whole layout exists to answer, and replacing the screen outright
        // on the frame the breakpoint crosses reads as a glitch — the node bar
        // and the pane are different enough that the eye cannot follow one into
        // the other. A fade is short enough not to be in the way and long
        // enough to say the two are the same screen.
        Crossfade(
            targetState = twoPane,
            animationSpec = tween(durationMillis = SHELL_SWAP_MILLIS),
            label = "shell",
        ) { wide ->
            if (wide) {
                WideShell(shell = shell, panel = panel)
            } else {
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
            }
        }

        pendingDelete?.let { target ->
            DeleteConfigDialog(
                name = target.displayNameMasked(hideAddresses),
                disconnects = target.id == selectedConfig?.id && phase.isLive,
                onConfirm = {
                    viewModel.deleteConfig(target.id)
                    pendingDelete = null
                },
                onDismiss = { pendingDelete = null },
            )
        }
    }
}

/** "Delete <name>?" — what the row's always-visible delete button asks before it acts. */
@Composable
private fun DeleteConfigDialog(
    name: String,
    disconnects: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.delete_config_title)) },
        text = {
            Text(
                if (disconnects) {
                    stringResource(Res.string.delete_config_message_connected, name)
                } else {
                    stringResource(Res.string.delete_config_message, name)
                },
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(Res.string.delete)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) }
        },
    )
}

/**
 * The parts of [MainScreen] both shells draw, bundled so each shell keeps a
 * readable signature.
 */
@Immutable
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
    // screen bottom, which is why its measured height is padding here rather
    // than an inset: the pane must end where the bar begins, or a short window
    // centres the power button underneath it.
    StatusPane(
        readout = shell.readout,
        heightMode = shell.layoutMode.height,
        onPowerClick = shell.onPowerClick,
        onToggleHideAddresses = shell.onToggleHideAddresses,
        modifier =
            Modifier
                .fillMaxSize()
                // Top and sides from the insets; the bottom comes from the bar,
                // whose measured height already contains the platform's bottom
                // inset — taking both would count the nav bar twice.
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
                ).padding(bottom = nodeSelectorHeightDp),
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

    // Node selector pinned to the bottom. Given the phase rather than the whole
    // VpnState: the bar only colours its dot by it, and the state object carries
    // byte counters that would churn the bar once a second while connected.
    NodeSelector(
        selectedConfig = selectedConfig,
        connected = shell.readout.phase == ConnectionPhase.Connected,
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
    scrimHazeStyle: HazeBlurStyle,
    panel: @Composable () -> Unit,
) {
    UnstyledModalBottomSheet(
        state = sheetState,
        overlay = {
            Scrim(
                modifier = Modifier.hazeBlur(input = HazeInput.Sources(hazeState), style = scrimHazeStyle),
                scrimColor = Color.Transparent,
                enter = fadeIn(),
                exit = fadeOut(),
            )
        },
    ) {
        Sheet(
            modifier = Modifier.fillMaxWidth(),
        ) {
            // The pane's radius, mirrored onto the two corners a sheet has —
            // one shape language, whichever host the panel lands in.
            val sheetShape =
                MaterialTheme.shapes.extraLarge.copy(
                    bottomEnd = CornerSize(0.dp),
                    bottomStart = CornerSize(0.dp),
                )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .shadow(elevation = 16.dp, shape = sheetShape, clip = false)
                        .background(AppTheme.brand.panel, sheetShape)
                        .padding(top = 12.dp),
            ) {
                // Drag handle
                DragIndication(
                    modifier =
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .size(width = 40.dp, height = 4.dp)
                            .clip(MaterialTheme.shapes.extraSmall)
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
    BoxWithConstraints(
        // Inside the insets, so maxWidth is width the panes can actually spend.
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        // Measured here rather than passed down: BoxWithConstraints sees the
        // width after the insets, which is the width the two panes divide.
        val paneWidth = serverPaneWidth(maxWidth, shell.layoutMode, LocalDensity.current.fontScale)
        Row(modifier = Modifier.fillMaxSize()) {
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
                    modifier = Modifier.fillMaxSize(),
                )
                SnackbarHost(
                    hostState = shell.snackbarHostState,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                )
            }
            val paneShape = MaterialTheme.shapes.large
            Column(
                modifier =
                    Modifier
                        .fillMaxHeight()
                        .width(paneWidth)
                        .padding(top = 16.dp, end = 16.dp, bottom = 16.dp)
                        .shadow(elevation = 16.dp, shape = paneShape, clip = false)
                        // A brand panel rather than a surface container role:
                        // the page and the container tones sit within a few
                        // percent of each other, so the pane read as a drop
                        // shadow rather than a plane. The hairline is what
                        // actually seats it — it survives the shadow being
                        // invisible against a light background.
                        .background(AppTheme.brand.panel, paneShape)
                        .border(PANEL_BORDER_WIDTH, AppTheme.brand.panelBorder, paneShape)
                        // The shadow must not clip — it draws outside the shape
                        // — but the content must: a full list otherwise runs its
                        // last row, and its ripple, over the rounded corners.
                        .clip(paneShape)
                        // Bottom to match: the sheet gets the same from the
                        // spacer its host appends after the panel.
                        .padding(top = 16.dp, bottom = 16.dp),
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
 * timeout lost that race, and because the lookup folds every failure
 * into null, the field then stayed blank for the whole session even once the
 * tunnel came good.
 */
@Composable
private fun rememberExitIpInfo(phase: ConnectionPhase): State<PublicIpInfo?> {
    val checks = LocalTunnelChecks.current
    return produceState<PublicIpInfo?>(null, phase) {
        when (phase) {
            ConnectionPhase.Connected -> {
                var backoff = IP_LOOKUP_INITIAL_BACKOFF
                while (true) {
                    val info = checks.exitIp()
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
}

/** The screen's backdrop: a vertical gradient tinted by the tunnel's phase. */
@Composable
private fun rememberBackgroundBrush(phase: ConnectionPhase): Brush {
    val surfaceColor = MaterialTheme.colorScheme.surface
    val brand = AppTheme.brand
    return remember(phase, surfaceColor, brand) {
        Brush.verticalGradient(
            colors =
                listOf(
                    surfaceColor,
                    when (phase) {
                        ConnectionPhase.Connected, ConnectionPhase.Disconnecting ->
                            brand.liveGlow.copy(alpha = 0.08f)
                        ConnectionPhase.Connecting -> brand.accentGlow.copy(alpha = 0.04f)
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
    val deviceReleaseUnconfirmedMessage = stringResource(Res.string.device_release_unconfirmed)

    val errorMessage =
        (vpnState as? VpnState.Error)?.let {
            stringResource(Res.string.vpn_error, it.localizedReason())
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

    // Non-fatal warnings from the controller: the POST_NOTIFICATIONS-denied
    // message on Android, and on desktop a stop the daemon could not confirm
    // released the tunnel device. iOS never emits.
    LaunchedEffect(vpnController) {
        vpnController.warnings.collect { warning ->
            val message =
                when (warning) {
                    VpnWarning.NotificationPermissionDenied -> notificationDeniedMessage
                    VpnWarning.DeviceReleaseUnconfirmed -> deviceReleaseUnconfirmedMessage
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

/** Up, or on its way up or down: anything a delete would tear down mid-session. */
internal val ConnectionPhase.isLive: Boolean
    get() =
        this == ConnectionPhase.Connecting ||
            this == ConnectionPhase.Connected ||
            this == ConnectionPhase.Disconnecting

internal val VpnState.phase: ConnectionPhase
    get() =
        when (this) {
            VpnState.Disconnected -> ConnectionPhase.Disconnected
            VpnState.Connecting -> ConnectionPhase.Connecting
            is VpnState.Connected -> ConnectionPhase.Connected
            VpnState.Disconnecting -> ConnectionPhase.Disconnecting
            is VpnState.Error -> ConnectionPhase.Failed
        }
