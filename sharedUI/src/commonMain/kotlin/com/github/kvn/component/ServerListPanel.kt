package com.github.kvn.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.LatencyResult
import com.github.kvn.theme.VpnOrange
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.add_server
import kvn.sharedui.generated.resources.hide_addresses
import kvn.sharedui.generated.resources.ic_add
import kvn.sharedui.generated.resources.ic_refresh
import kvn.sharedui.generated.resources.ic_swap_vert
import kvn.sharedui.generated.resources.ic_visibility
import kvn.sharedui.generated.resources.ic_visibility_off
import kvn.sharedui.generated.resources.no_servers
import kvn.sharedui.generated.resources.refresh_latency
import kvn.sharedui.generated.resources.select_server
import kvn.sharedui.generated.resources.show_addresses
import kvn.sharedui.generated.resources.sort_by_latency
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

/**
 * The server list with its header controls and the DNS selector. Hosted in the
 * modal bottom sheet at compact width and as a permanent pane at wide width;
 * the panel itself does not know which.
 *
 * @param showAddButton true in the wide pane, where the [NodeSelector] bar that
 *   normally carries the add button is not composed.
 */
@Composable
fun ServerListPanel(
    state: ServerListState,
    actions: ServerListActions,
    controls: ServerListControls,
    showAddButton: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        PanelHeader(
            hideAddresses = state.hideAddresses,
            sortByLatency = state.sortByLatency,
            canRefreshLatency = state.canRefreshLatency,
            showAddButton = showAddButton,
            controls = controls,
        )

        Spacer(Modifier.height(12.dp))

        if (state.configs.isEmpty()) {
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
            // weight(fill = false) so a short list stays short in the sheet,
            // while a long one yields the bottom of the pane to the DNS row
            // instead of pushing it off-screen.
            LazyColumn(
                modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
            ) {
                itemsIndexed(
                    items = state.configs,
                    key = { _, config -> config.id },
                ) { _, config ->
                    ConfigListItem(
                        config = config,
                        isSelected = config.id == state.selectedConfigId,
                        hideAddresses = state.hideAddresses,
                        latency = state.latencyByConfigId[config.id] ?: LatencyResult.NotMeasured,
                        actions =
                            ConfigRowActions(
                                onSelect = { actions.onSelect(config.id) },
                                onEdit = { actions.onEdit(config.id) },
                                onDelete = { actions.onDelete(config.id) },
                            ),
                    )
                }
            }
        }

        DnsChoiceSelector(
            current = state.dnsChoice,
            onSelect = controls.onSetDnsChoice,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

/** Title plus the refresh / hide-addresses / sort toggles, and the add button in the wide pane. */
@Composable
private fun PanelHeader(
    hideAddresses: Boolean,
    sortByLatency: Boolean,
    canRefreshLatency: Boolean,
    showAddButton: Boolean,
    controls: ServerListControls,
) {
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        IconButton(onClick = controls.onRefreshLatency, enabled = canRefreshLatency) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_refresh),
                contentDescription = stringResource(Res.string.refresh_latency),
            )
        }
        IconButton(onClick = controls.onToggleHideAddresses) {
            Icon(
                imageVector =
                    vectorResource(
                        if (hideAddresses) Res.drawable.ic_visibility_off else Res.drawable.ic_visibility,
                    ),
                contentDescription =
                    stringResource(
                        if (hideAddresses) Res.string.show_addresses else Res.string.hide_addresses,
                    ),
                tint = if (hideAddresses) accent else muted,
            )
        }
        IconButton(onClick = controls.onToggleSortByLatency) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_swap_vert),
                contentDescription = stringResource(Res.string.sort_by_latency),
                tint = if (sortByLatency) accent else muted,
            )
        }
        if (showAddButton) {
            IconButton(onClick = controls.onAdd) {
                Icon(
                    imageVector = vectorResource(Res.drawable.ic_add),
                    contentDescription = stringResource(Res.string.add_server),
                    // The bar's add button is orange on every other screen; the
                    // theme primary would make this one the odd blue out.
                    tint = VpnOrange,
                )
            }
        }
    }
}
