package com.github.kvn.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The runtime counters shoes reports from `shoes_get_stats()` /
 * `ShoesNative.getStats()`, added in shoes 0.2.14.
 *
 * [uploadBytes] and [downloadBytes] are the same two totals the traffic
 * callback already delivers, measured at the TUN edge. [activeConnections] is
 * the one figure the callback has no equivalent for: live TCP connections
 * through the tunnel.
 *
 * Each [outbounds] entry is measured at the proxy instead — its bytes are
 * application payload to and from that server, and its connection count is
 * streams open to it. The two measurements are not expected to agree to the
 * byte. KVN generates one outbound per tunnel, so the list has a single entry
 * whose totals shadow the ones above; it is carried because the shape is
 * shoes' and shrinking it here would only have to be undone.
 */
@Serializable
data class ShoesStats(
    @SerialName("upload_bytes") val uploadBytes: Long = 0,
    @SerialName("download_bytes") val downloadBytes: Long = 0,
    @SerialName("active_connections") val activeConnections: Int = 0,
    val outbounds: List<OutboundStats> = emptyList(),
)

@Serializable
data class OutboundStats(
    val name: String,
    @SerialName("upload_bytes") val uploadBytes: Long = 0,
    @SerialName("download_bytes") val downloadBytes: Long = 0,
    @SerialName("active_connections") val activeConnections: Int = 0,
)

/**
 * Unknown keys are ignored on purpose: shoes documents that later releases may
 * add keys to this document, so a host that refuses them would break on a
 * version bump that is otherwise a drop-in.
 */
private val statsJson = Json { ignoreUnknownKeys = true }

/**
 * Parses what `getStats()` returned, or null when there is nothing to read.
 *
 * A null [raw] is not a verdict on the build. A library compiled without
 * `control-stats` returns null always, but so does a momentary allocation
 * failure, so a caller must poll rather than latch the first null as "this
 * build has no stats". Malformed JSON is treated the same way — shoes
 * guarantees a non-null document is well formed, so anything else is a
 * surprise to be ignored rather than surfaced.
 */
fun parseShoesStats(raw: String?): ShoesStats? {
    val text = raw?.takeIf { it.isNotBlank() } ?: return null
    return runCatching { statsJson.decodeFromString<ShoesStats>(text) }.getOrNull()
}
