package com.github.kvn.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The `type` values the JSON form may carry; absent is accepted and decided by the keys present. */
private val SUPPORTED_TYPES = setOf("awg", "amneziawg", "wg", "wireguard")

/** Top-level keys and the `[Interface]` keys they are: the JSON is snake_case, the INI is amneziawg-tools'. */
private val INTERFACE_KEYS =
    listOf(
        "private_key" to "PrivateKey",
        "address" to "Address",
        "mtu" to "MTU",
        "jc" to "Jc",
        "jmin" to "Jmin",
        "jmax" to "Jmax",
        "s1" to "S1",
        "s2" to "S2",
        "s3" to "S3",
        "s4" to "S4",
        "h1" to "H1",
        "h2" to "H2",
        "h3" to "H3",
        "h4" to "H4",
        "i1" to "I1",
        "i2" to "I2",
        "i3" to "I3",
        "i4" to "I4",
        "i5" to "I5",
        "header_protection_key" to "HeaderProtectionKey",
        "content_padding_addition" to "ContentPaddingAddition",
        "rekey_after_time" to "RekeyAfterTime",
        "rekey_timeout" to "RekeyTimeout",
        "reject_after_time" to "RejectAfterTime",
        "keepalive_timeout" to "KeepaliveTimeout",
        "max_handshake_attempts" to "MaxHandshakeAttempts",
        "random_trailers" to "RandomTrailers",
        "disable_cookies" to "DisableCookies",
    )

/** Keys of the first `peers` entry and the `[Peer]` keys they are; the endpoint is assembled separately. */
private val PEER_KEYS =
    listOf(
        "public_key" to "PublicKey",
        "preshared_key" to "PresharedKey",
        "allowed_ips" to "AllowedIPs",
        "persistent_keepalive_interval" to "PersistentKeepalive",
        "endpoint" to "Endpoint",
    )

/**
 * Parses the JSON form of a WireGuard or AmneziaWG tunnel, as the Amnezia
 * client exports it: a flat object with snake_case keys (`private_key`,
 * `address`, `jc`, `h1`, `i1`, `header_protection_key`, …), a `peers` array
 * whose first entry carries the server (`address` and `port`, `public_key`,
 * `preshared_key`, `allowed_ips`, `persistent_keepalive_interval`), a `tag`,
 * and `"type": "awg"`. Every AmneziaWG 2.0 to 3.1 parameter maps one to one
 * onto the `[Interface]` key amneziawg-tools writes, so the JSON is read into
 * those keys and built by the INI parser's own second half: one set of
 * validations, one way to tell AmneziaWG from WireGuard (by the keys present),
 * one place the defaults live. Keys the app has no use for (`dns`,
 * `useIntegratedTun`) are ignored; a blank value is absent, as in the INI.
 *
 * An object with `containers` is the Amnezia client's server JSON instead,
 * the one a `vpn://` key carries, and is read as that ([parseAmneziaServerJson]).
 *
 * Throws [IllegalArgumentException] for a type that is not a WireGuard
 * family, a missing peer, or anything the INI parser would reject.
 */
fun parseAmneziaJsonConfig(
    text: String,
    tag: String? = null,
): ServerConfig {
    val root = parseJsonObject(text)
    // The Amnezia client's own server JSON, as inside a vpn:// key, or a
    // subscription's, which that parser refuses with its own reason.
    if (isAmneziaServerJson(root)) return parseAmneziaServerJson(root, tag)
    val type = root["type"]?.asIniValue()?.lowercase()
    require(type == null || type in SUPPORTED_TYPES) {
        "Unsupported config type \"$type\" — only WireGuard and AmneziaWG JSON configs are accepted"
    }

    val iface = mutableMapOf<String, String>()
    for ((json, ini) in INTERFACE_KEYS) root[json]?.asIniValue()?.let { iface[ini] = it }

    val peers = root["peers"] as? JsonArray
    require((peers?.size ?: 0) <= 1) { MORE_THAN_ONE_PEER }
    val first =
        peers?.firstOrNull() as? JsonObject
            ?: throw IllegalArgumentException("Missing peers: the JSON config names no server")
    val peer = mutableMapOf<String, String>()
    for ((json, ini) in PEER_KEYS) first[json]?.asIniValue()?.let { peer[ini] = it }
    if ("Endpoint" !in peer) {
        val host = first["address"]?.asIniValue()
        val port = first["port"]?.asIniValue()
        if (host != null && port != null) {
            peer["Endpoint"] = (if (':' in host) "[$host]" else host) + ":" + port
        }
    }

    return buildWireGuardConfig(iface, peer, tag ?: root["tag"]?.asIniValue())
}

private fun parseJsonObject(text: String): JsonObject =
    parseJsonObjectOrNull(text) ?: throw IllegalArgumentException("Not a JSON object")

/** [text] as a JSON object, or null when it is not JSON or not an object. */
internal fun parseJsonObjectOrNull(text: String): JsonObject? =
    runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

/**
 * The element as the INI parser would read it: a primitive's text, an array
 * joined with `, ` (`address`, `allowed_ips`), and nothing for a blank, a
 * `null` or an object — a blank value is absent in the INI too, and an
 * explicit `null` is a primitive whose text is "null", which would otherwise
 * become a literal key.
 */
private fun JsonElement.asIniValue(): String? =
    when (this) {
        is JsonNull -> null
        is JsonPrimitive -> content.takeIf { it.isNotBlank() }
        is JsonArray -> mapNotNull { it.asIniValue() }.joinToString(", ").takeIf { it.isNotBlank() }
        else -> null
    }
