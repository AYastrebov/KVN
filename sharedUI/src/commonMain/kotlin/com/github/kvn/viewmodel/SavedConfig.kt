package com.github.kvn.viewmodel

import com.github.kvn.engine.RemovedProtocolException
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.parseShareLink
import kotlinx.serialization.Serializable

/**
 * UI-side persistable wrapper around a proxy share link.
 *
 * The share link is the canonical source of truth — the same string the user
 * pasted or scanned. Storing the URL avoids requiring `@Serializable` on the
 * shared engine models, at the cost that a link for a protocol KVN has since
 * dropped outlives the code that read it — see [configOrNull].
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
 * Why this saved config no longer parses, when the cause is a protocol KVN
 * dropped rather than a malformed link — null in every other case.
 *
 * Without this a stored `vmess://` entry would keep appearing in the list and
 * simply refuse to connect, with nothing on screen explaining it.
 */
fun SavedConfig.removedProtocolReason(): String? =
    runCatching { parseShareLink(shareLink) }
        .exceptionOrNull()
        .let { it as? RemovedProtocolException }
        ?.message

/**
 * Two configs point at the same server when their credentials + host + port match.
 * For VLESS, includes the UUID, so two accounts on one server stay distinct.
 * Falls back to trimmed-URL equality if the URL doesn't parse.
 */
fun SavedConfig.isSameServerAs(other: SavedConfig): Boolean {
    val a = configOrNull()
    val b = other.configOrNull()
    if (a == null || b == null) return shareLink.trim() == other.shareLink.trim()
    if (!a.host.equals(b.host, ignoreCase = true) || a.port != b.port) return false
    // Different VLESS accounts on the same server are distinct servers to the user
    val uuidA = (a as? VlessConfig)?.uuid
    val uuidB = (b as? VlessConfig)?.uuid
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
