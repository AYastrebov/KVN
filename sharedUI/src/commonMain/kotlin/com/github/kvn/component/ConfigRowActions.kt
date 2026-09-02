package com.github.kvn.component

/** The three row actions, bundled so [ConfigListItem] keeps a readable signature. */
internal data class ConfigRowActions(
    val onSelect: () -> Unit,
    val onEdit: () -> Unit,
    val onDelete: () -> Unit,
)
