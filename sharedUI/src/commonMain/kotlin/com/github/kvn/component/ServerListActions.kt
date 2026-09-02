package com.github.kvn.component

import com.github.kvn.engine.DnsChoice

/**
 * What a row in [ServerListPanel] can do to its server.
 *
 * Dismissal is not in here: the compact shell wraps [onSelect] and [onEdit] to
 * also hide its sheet, the wide pane passes them straight through.
 */
class ServerListActions(
    val onSelect: (String) -> Unit,
    val onEdit: (String) -> Unit,
    val onDelete: (String) -> Unit,
)

/** The panel's own controls — its header buttons and the DNS selector below the list. */
class ServerListControls(
    val onAdd: () -> Unit,
    val onRefreshLatency: () -> Unit,
    val onToggleHideAddresses: () -> Unit,
    val onToggleSortByLatency: () -> Unit,
    val onSetDnsChoice: (DnsChoice) -> Unit,
)
