package com.github.kvn.component

import androidx.compose.runtime.Immutable

/**
 * What a row in [ServerListPanel] can do to its server.
 *
 * Sheet dismissal is folded into [onSelect] and [onEdit] by the screen that
 * builds these — the wide pane has no sheet, and hiding a hidden sheet is a
 * no-op, so one set of handlers serves both layouts.
 *
 * Both holders are [Immutable] and are meant to be remembered by their owner:
 * built fresh on every pass they compare unequal, and the panel then re-runs on
 * every tick of the traffic counters.
 */
@Immutable
class ServerListActions(
    val onSelect: (String) -> Unit,
    val onEdit: (String) -> Unit,
    val onDelete: (String) -> Unit,
)

/** The panel's own header controls. */
@Immutable
class ServerListControls(
    val onAdd: () -> Unit,
    val onRefreshLatency: () -> Unit,
    val onToggleHideAddresses: () -> Unit,
    val onToggleSortByLatency: () -> Unit,
)
