package com.github.kvn.viewmodel

import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.VmessConfig
import com.github.kvn.engine.parseShareLink
import kotlinx.serialization.Serializable

/**
 * UI-side persistable wrapper around a proxy share link.
 *
 * The share link is the canonical source of truth — the same string the user
 * pasted or scanned. Supports all protocols: `vless://`, `vmess://`,
 * `trojan://`, `ss://`. Storing the URL avoids requiring `@Serializable`
 * on the shared engine models.
 */
@Serializable
data class SavedConfig(
    val id: String,
    val displayName: String,
    val shareLink: String,
)

/** Parse the share link into a typed [ServerConfig], or null if malformed. */
fun SavedConfig.configOrNull(): ServerConfig? = runCatching { parseShareLink(shareLink) }.getOrNull()

/**
 * Two configs point at the same server when their credentials + host + port match.
 * For UUID-based protocols (VLESS/VMess), includes the UUID in the comparison.
 * Falls back to trimmed-URL equality if the URL doesn't parse.
 */
fun SavedConfig.isSameServerAs(other: SavedConfig): Boolean {
    val a = configOrNull()
    val b = other.configOrNull()
    if (a == null || b == null) return shareLink.trim() == other.shareLink.trim()
    if (!a.host.equals(b.host, ignoreCase = true) || a.port != b.port) return false
    // For UUID-based protocols, different accounts on the same server are distinct
    val uuidA = (a as? VlessConfig)?.uuid ?: (a as? VmessConfig)?.uuid
    val uuidB = (b as? VlessConfig)?.uuid ?: (b as? VmessConfig)?.uuid
    return if (uuidA != null && uuidB != null) uuidA == uuidB else true
}

/**
 * Single-blob persistable form of the saved server list plus current selection.
 * Stored under one KSafe key as a JSON blob — see [com.github.kvn.storage.ConfigStore].
 */
@Serializable
data class ConfigSnapshot(
    val configs: List<SavedConfig> = emptyList(),
    val selectedId: String? = null,
    val dnsProvider: String = "System",
    val sortByLatency: Boolean = false,
)
