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
import com.github.kvn.theme.AppTheme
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
 * The server list with its header controls. Hosted in the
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
            state = state,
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
            // fill = false so the modal sheet still wraps its content: with
            // fill = true the list claims the sheet's whole height and the
            // sheet opens full-screen over the status bar.
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false).padding(horizontal = 16.dp),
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
    }
}

/** Title plus the refresh / hide-addresses / sort toggles, and the add button in the wide pane. */
@Composable
private fun PanelHeader(
    state: ServerListState,
    showAddButton: Boolean,
    controls: ServerListControls,
) {
    val accent = AppTheme.brand.accent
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
        if (state.latencyEnabled) {
            IconButton(onClick = controls.onRefreshLatency, enabled = state.canRefreshLatency) {
                Icon(
                    imageVector = vectorResource(Res.drawable.ic_refresh),
                    contentDescription = stringResource(Res.string.refresh_latency),
                )
            }
        }
        IconButton(onClick = controls.onToggleHideAddresses) {
            Icon(
                imageVector =
                    vectorResource(
                        if (state.hideAddresses) Res.drawable.ic_visibility_off else Res.drawable.ic_visibility,
                    ),
                contentDescription =
                    stringResource(
                        if (state.hideAddresses) Res.string.show_addresses else Res.string.hide_addresses,
                    ),
                tint = if (state.hideAddresses) accent else muted,
            )
        }
        // Sorting by latency needs latency. With measuring off there is none to
        // sort by, so the control would light up and reorder nothing — the same
        // lie the refresh button would tell one icon to its left.
        if (state.latencyEnabled) {
            IconButton(onClick = controls.onToggleSortByLatency) {
                Icon(
                    imageVector = vectorResource(Res.drawable.ic_swap_vert),
                    contentDescription = stringResource(Res.string.sort_by_latency),
                    tint = if (state.sortByLatency) accent else muted,
                )
            }
        }
        if (showAddButton) {
            IconButton(onClick = controls.onAdd) {
                Icon(
                    imageVector = vectorResource(Res.drawable.ic_add),
                    contentDescription = stringResource(Res.string.add_server),
                    tint = AppTheme.brand.accent,
                )
            }
        }
    }
}
