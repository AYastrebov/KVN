package com.github.kvn.viewmodel

import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.parseVlessUrl
import kotlinx.serialization.Serializable

/**
 * UI-side persistable wrapper around a VLESS share link.
 *
 * The URL is the canonical source of truth — the same string the user pasted
 * or scanned, and the only field needed to reconstruct the typed [VlessConfig]
 * via [parseVlessUrl]. Storing the URL avoids requiring `@Serializable` on the
 * shared engine model.
 */
@Serializable
data class SavedConfig(
    val id: String,
    val displayName: String,
    val vlessUrl: String,
)

fun SavedConfig.vlessOrNull(): VlessConfig? =
    runCatching { parseVlessUrl(vlessUrl) }.getOrNull()

/**
 * Two configs point at the same server when their parsed `(uuid, host, port)` triple
 * matches — tag/displayName differences don't count, since the same VLESS link is
 * often re-shared with a different label. Falls back to trimmed-URL equality if the
 * URL doesn't parse, so unparseable-but-identical pastes still register as duplicates.
 */
fun SavedConfig.isSameServerAs(other: SavedConfig): Boolean {
    val a = vlessOrNull()
    val b = other.vlessOrNull()
    return if (a != null && b != null) {
        a.uuid == b.uuid && a.host.equals(b.host, ignoreCase = true) && a.port == b.port
    } else {
        vlessUrl.trim() == other.vlessUrl.trim()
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
