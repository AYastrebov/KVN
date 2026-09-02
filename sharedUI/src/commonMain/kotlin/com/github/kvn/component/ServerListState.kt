package com.github.kvn.component

import com.github.kvn.engine.DnsChoice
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
    val dnsChoice: DnsChoice,
)
