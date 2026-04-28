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
