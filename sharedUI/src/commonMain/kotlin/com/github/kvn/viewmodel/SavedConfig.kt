package com.github.kvn.viewmodel

import com.github.kvn.engine.ServerConfig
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
 * Two configs point at the same server when their parsed `(host, port)` pair
 * matches. Falls back to trimmed-URL equality if the URL doesn't parse.
 */
fun SavedConfig.isSameServerAs(other: SavedConfig): Boolean {
    val a = configOrNull()
    val b = other.configOrNull()
    return if (a != null && b != null) {
        a.host.equals(b.host, ignoreCase = true) && a.port == b.port
    } else {
        shareLink.trim() == other.shareLink.trim()
    }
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
)
