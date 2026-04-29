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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.composables.core.DragIndication
import com.composables.core.ModalBottomSheet
import com.composables.core.Scrim
import com.composables.core.Sheet
import com.composables.core.SheetDetent
import com.composables.core.rememberModalBottomSheetState
import com.github.kvn.component.NodeSelector
import com.github.kvn.component.PowerButton
import com.github.kvn.engine.VpnState
import com.github.kvn.net.PublicIpInfo
import com.github.kvn.net.PublicIpInfoFetcher
import com.github.kvn.theme.VpnGreenGlow
import com.github.kvn.theme.VpnOrange
import com.github.kvn.theme.VpnOrangeGlow
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.vlessOrNull
import com.github.kvn.viewmodel.VpnViewModel
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kvn.sharedui.generated.resources.notification_permission_denied
import kvn.sharedui.generated.resources.select_server_first
import kvn.sharedui.generated.resources.switch_action
import kvn.sharedui.generated.resources.switch_to_config
import kvn.sharedui.generated.resources.vpn_error
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.connected
import kvn.sharedui.generated.resources.ic_check
import kvn.sharedui.generated.resources.ic_delete
import kvn.sharedui.generated.resources.ic_edit
import kvn.sharedui.generated.resources.connecting
import kvn.sharedui.generated.resources.disconnected
import kvn.sharedui.generated.resources.disconnecting
import kvn.sharedui.generated.resources.error
import kvn.sharedui.generated.resources.no_servers
import kvn.sharedui.generated.resources.select_server
import kvn.sharedui.generated.resources.tap_to_connect
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource
import kotlin.time.Duration.Companion.seconds

@Composable
fun MainScreen(
    viewModel: VpnViewModel,
    vpnController: VpnController,
    onAddConfig: () -> Unit,
    onEditConfig: (String) -> Unit,
) {
    val vpnState by vpnController.state.collectAsState()
    val selectedConfig by viewModel.selectedConfig.collectAsState()
    val configs by viewModel.configs.collectAsState()

    // Tick once a second while connected; reset when fully disconnected. Held in
    // Compose state because the VpnController surface only exposes coarse VpnState
    // — and the timer is presentation-only.
    val connectionSeconds by produceState(0L, vpnState) {
        when (vpnState) {
            is VpnState.Connected -> while (true) {
                delay(1.seconds)
                value += 1
            }
            VpnState.Disconnected -> value = 0L
            else -> { /* keep last value during Connecting / Disconnecting / Error */ }
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    var nodeSelectorHeightDp by remember { mutableStateOf(0.dp) }
    val noConfigMessage = stringResource(Res.string.select_server_first)
    val errorTemplate = stringResource(Res.string.vpn_error)
    val notificationDeniedMessage = stringResource(Res.string.notification_permission_denied)

    val errorMessage = (vpnState as? VpnState.Error)?.let {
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
    val pendingSwitchMessage = if (pending != null) {
        stringResource(Res.string.switch_to_config, pending.displayName)
    } else null
    LaunchedEffect(pendingSwitchMessage) {
        val message = pendingSwitchMessage ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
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
            val message = when (warning) {
                VpnWarning.NotificationPermissionDenied -> notificationDeniedMessage
            }
            snackbarHostState.showSnackbar(message)
        }
    }

    // Public IP / country, refreshed every time the tunnel comes up. Cleared on
    // teardown so a stale exit IP doesn't linger after disconnect.
    var ipInfo by remember { mutableStateOf<PublicIpInfo?>(null) }
    LaunchedEffect(vpnState) {
        when (vpnState) {
            is VpnState.Connected -> ipInfo = PublicIpInfoFetcher.fetch()
            VpnState.Disconnected -> ipInfo = null
            else -> { /* keep last value during Connecting / Disconnecting / Error */ }
        }
    }

    val hazeState = remember { HazeState() }

    val sheetState = rememberModalBottomSheetState(
        initialDetent = SheetDetent.Hidden,
        detents = listOf(SheetDetent.Hidden, SheetDetent.FullyExpanded),
    )

    Box(
        modifier = Modifier.fillMaxSize(),
    ) {
        // Background with haze source — fills the entire screen, including
        // under the status and nav bars, so the gradient + blur look seamless.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.surface,
                            when (vpnState) {
                                is VpnState.Connected, VpnState.Disconnecting -> VpnGreenGlow.copy(alpha = 0.08f)
                                VpnState.Connecting -> VpnOrangeGlow.copy(alpha = 0.04f)
                                else -> MaterialTheme.colorScheme.surface
                            },
                            MaterialTheme.colorScheme.surface,
                        ),
                    ),
                ),
        )

        // Main content — pad away from status bar / nav bar so text and the
        // power button never sit under system UI. The NodeSelector handles its
        // own nav-bar inset internally so it can render its background flush
        // to the screen bottom.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(60.dp))

            // Status text
            AnimatedContent(
                targetState = vpnState,
                transitionSpec = {
                    (fadeIn(spring(stiffness = Spring.StiffnessLow)) +
                            scaleIn(initialScale = 0.92f, animationSpec = spring(stiffness = Spring.StiffnessLow)))
                        .togetherWith(
                            fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
                                    scaleOut(targetScale = 1.08f, animationSpec = spring(stiffness = Spring.StiffnessMedium))
                        )
                },
            ) { state ->
                Text(
                    text = when (state) {
                        is VpnState.Connected -> stringResource(Res.string.connected)
                        VpnState.Disconnected -> stringResource(Res.string.disconnected)
                        VpnState.Connecting -> stringResource(Res.string.connecting)
                        VpnState.Disconnecting -> stringResource(Res.string.disconnecting)
                        is VpnState.Error -> stringResource(Res.string.error)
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
                                vpnController.start(current.vlessUrl, viewModel.dnsProvider.value)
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
            Box(
                modifier = Modifier.height(140.dp).fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // Timer
                    AnimatedVisibility(
                        visible = vpnState is VpnState.Connected || vpnState == VpnState.Disconnecting,
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                    ) {
                        Text(
                            text = formatTime(connectionSeconds),
                            style = MaterialTheme.typography.titleLarge,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }

                    // Public IP + country (proxy exit) — visible only while the
                    // tunnel has actually been up and the lookup succeeded. IP on
                    // one line, country on the next, so neither competes with the
                    // timer for visual weight.
                    AnimatedVisibility(
                        visible = ipInfo != null &&
                            (vpnState is VpnState.Connected || vpnState == VpnState.Disconnecting),
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                    ) {
                        ipInfo?.let { info ->
                            Column(
                                modifier = Modifier.padding(top = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = info.ip,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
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

                    // Hint text when disconnected
                    AnimatedVisibility(
                        visible = vpnState == VpnState.Disconnected,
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
            }

            Spacer(Modifier.weight(1f))
        }

        // Snackbar above the node selector. Lift = node selector's measured
        // height (which already includes the platform's bottom inset) + 8dp
        // gap, so the snackbar always clears the home indicator on iOS and
        // the gesture bar on Android without a hardcoded inset estimate.
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = nodeSelectorHeightDp + 8.dp),
        )

        // Node selector pinned to bottom — blurred background via haze
        NodeSelector(
            selectedConfig = selectedConfig,
            vpnState = vpnState,
            onNodeClick = { sheetState.targetDetent = SheetDetent.FullyExpanded },
            onAddClick = onAddConfig,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { size ->
                    nodeSelectorHeightDp = with(density) { size.height.toDp() }
                }
                .hazeEffect(hazeState),
        )

        // Config list bottom sheet
        ModalBottomSheet(state = sheetState) {
            Scrim(
                scrimColor = Color.Black.copy(alpha = 0.4f),
                enter = fadeIn(),
                exit = fadeOut(),
            )

            Sheet(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            MaterialTheme.colorScheme.surface,
                            RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                        )
                        .padding(top = 12.dp),
                ) {
                    // Drag handle
                    DragIndication(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .size(width = 40.dp, height = 4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)),
                    )

                    Spacer(Modifier.height(16.dp))

                    Text(
                        text = stringResource(Res.string.select_server),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )

                    Spacer(Modifier.height(12.dp))

                    if (configs.isEmpty()) {
                        Text(
                            text = stringResource(Res.string.no_servers),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(horizontal = 24.dp, vertical = 32.dp)
                                .fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            itemsIndexed(
                                items = configs,
                                key = { _, config -> config.id },
                            ) { _, config ->
                                ConfigListItem(
                                    config = config,
                                    isSelected = config.id == selectedConfig?.id,
                                    onSelect = {
                                        viewModel.selectConfig(config.id)
                                        sheetState.targetDetent = SheetDetent.Hidden
                                    },
                                    onEdit = {
                                        sheetState.targetDetent = SheetDetent.Hidden
                                        onEditConfig(config.id)
                                    },
                                    onDelete = { viewModel.deleteConfig(config.id) },
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun ConfigListItem(
    config: SavedConfig,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val parsed = config.vlessOrNull()
    val subtitle = parsed?.let { "${it.host}:${it.port}" } ?: config.vlessUrl
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Selection indicator
        AnimatedVisibility(
            visible = isSelected,
            enter = scaleIn(spring(dampingRatio = 0.6f)) + fadeIn(),
            exit = scaleOut() + fadeOut(),
        ) {
            Box(
                modifier = Modifier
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
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = config.displayName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_edit),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp),
            )
        }

        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_delete),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(18.dp),
            )
        }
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
