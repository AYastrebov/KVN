package com.github.kvn.component

import com.github.kvn.engine.LatencyResult
import com.github.kvn.viewmodel.SavedConfig

/**
 * Everything [ServerListPanel] draws, bundled so the panel and both of its
 * hosts keep readable signatures.
 *
 * @param configs already in display order — the caller applies the latency sort.
 */
data class ServerListState(
    val configs: List<SavedConfig>,
    val selectedConfigId: String?,
    val latencyByConfigId: Map<String, LatencyResult>,
    val hideAddresses: Boolean,
    val sortByLatency: Boolean,
    val canRefreshLatency: Boolean,
    /**
     * Whether latency is measured at all. False hides the refresh control
     * outright rather than disabling it — a button that cannot do anything in
     * any state is not a disabled button, it is a lie about what the app does.
     */
    val latencyEnabled: Boolean,
)
