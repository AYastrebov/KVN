package com.github.kvn.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal const val VPN_KEY_SCHEME = "vpn://"

internal const val AMNEZIA_PREMIUM_REFUSED =
    "Amnezia Premium keys are not supported: import the server config the Premium portal gives instead"

/**
 * The most a key's JSON may inflate to. A self-hosted AmneziaWG key is a few
 * kilobytes even with `I1`-`I5` signatures; past this it is not a key.
 */
internal const val MAX_VPN_KEY_JSON_BYTES = 1024 * 1024

/** Qt's `qCompress` puts the uncompressed length, big-endian, ahead of the zlib stream. */
private const val QT_LENGTH_PREFIX_BYTES = 4

/** A zlib stream's first byte at the window size every encoder uses: deflate, 32 KiB. */
private const val ZLIB_CMF = 0x78

private const val JSON_OBJECT_START = '{'

/** The container keys a WireGuard-family protocol sits under (`amnezia-awg`, `amnezia-awg2`, `amnezia-wireguard`). */
private val WIREGUARD_PROTOCOL_KEYS = listOf("awg", "wireguard")

/**
 * Keys that mark an Amnezia Premium or other API subscription key: the key
 * holds credentials for Amnezia's gateway, which hands out the server, rather
 * than a server. KVN does not take these, by decision: it imports servers,
 * not accounts. The `.conf` the Premium portal gives for a server is an
 * ordinary AmneziaWG config and imports as one.
 */
private val API_KEYS = listOf("api_config", "auth_data", "api_key", "api_endpoint")

/**
 * Parses an Amnezia `vpn://` key — what the Amnezia client's *Share* shows
 * as text and writes into `.vpn` files: base64url (no padding) of Qt's
 * `qCompress` of the server's JSON, which is a 4-byte length and a zlib
 * stream. The Amnezia client also takes the JSON base64-encoded without the
 * compression, and so does this.
 *
 * Only a key for a self-hosted AmneziaWG or WireGuard server is read; see
 * [parseAmneziaServerJson]. A `#name` after the payload, as some panels add,
 * names the server ahead of the key's own `description`.
 *
 * Throws [IllegalArgumentException] when the key does not decode, holds no
 * AmneziaWG or WireGuard server, or is a subscription key.
 */
@OptIn(ExperimentalEncodingApi::class)
fun parseAmneziaVpnKey(key: String): ServerConfig {
    val trimmed = key.trim()
    require(trimmed.startsWith(VPN_KEY_SCHEME, ignoreCase = true)) { "Not a vpn:// key" }
    val (payload, fragment) =
        trimmed.substring(VPN_KEY_SCHEME.length).split('#', limit = 2).let {
            it[0] to it.getOrNull(1)?.let(::percentDecode)?.takeIf(String::isNotBlank)
        }
    // A key copied out of a chat often arrives wrapped across lines, and some
    // tools emit the standard alphabet and padding: Qt reads both.
    val normalized =
        payload
            .filterNot(Char::isWhitespace)
            .replace('+', '-')
            .replace('/', '_')
    val bytes =
        runCatching {
            Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(normalized)
        }.getOrElse { throw IllegalArgumentException("Not a valid vpn:// key: the text after vpn:// is not base64") }
    val json = vpnKeyJson(bytes).decodeToString()
    val root =
        parseJsonObjectOrNull(json)
            ?: throw IllegalArgumentException("Not a valid vpn:// key: it holds no Amnezia server config")
    return parseAmneziaServerJson(root, fragment)
}

/**
 * The key's JSON bytes: not compressed at all, after Qt's length prefix, or a
 * bare zlib stream. JSON is recognised first: `{"text"` has `x`, the zlib
 * marker, where Qt's prefix ends. Neither compressed form can start with `{`
 * — a Qt prefix under 16 MiB starts with zero, and zlib with its marker.
 *
 * Bare zlib is recognised before Qt's prefix for the same reason: a stored
 * block 30 KiB long writes its length as `00 78`, which puts the marker at
 * byte 4 too. A Qt prefix that starts with the marker would announce nearly
 * 2 GiB, far past what is accepted, so nothing readable is lost by it.
 */
private fun vpnKeyJson(bytes: ByteArray): ByteArray {
    fun startsZlib(at: Int) = bytes.size > at + 1 && bytes[at] == ZLIB_CMF.toByte()
    val first = bytes.firstOrNull { !it.toInt().toChar().isWhitespace() }
    return when {
        first == JSON_OBJECT_START.code.toByte() -> bytes
        startsZlib(0) -> inflateZlib(bytes, MAX_VPN_KEY_JSON_BYTES)
        startsZlib(QT_LENGTH_PREFIX_BYTES) -> {
            // Declared length checked first, so a key that announces a bomb
            // is refused before anything is inflated.
            val declared =
                (0 until QT_LENGTH_PREFIX_BYTES).fold(0L) { acc, i ->
                    (acc shl Byte.SIZE_BITS) or bytes[i].toUByte().toLong()
                }
            require(declared <= MAX_VPN_KEY_JSON_BYTES) { "vpn:// key too large" }
            inflateZlib(bytes.copyOfRange(QT_LENGTH_PREFIX_BYTES, bytes.size), MAX_VPN_KEY_JSON_BYTES)
        }
        else -> bytes
    }
}

/** Whether [root] is the Amnezia client's server record, or a subscription's, rather than a flat export. */
internal fun isAmneziaServerJson(root: JsonObject): Boolean = "containers" in root || API_KEYS.any { it in root }

/**
 * Reads the server JSON the Amnezia client keeps for each server and shares
 * as a `vpn://` key: `containers[]`, each naming its `container`
 * (`amnezia-awg`, `amnezia-xray`, …) and holding the protocol's settings
 * under its own key, `defaultContainer`, `description` (the server's name)
 * and `hostName`. For AmneziaWG and WireGuard the settings' `last_config` — a
 * JSON object, usually written as a string of JSON — carries the whole client
 * `.conf` as `config`, which the INI parser reads.
 *
 * The container taken is `defaultContainer` when that is AmneziaWG or
 * WireGuard, else the only such container. Other protocols — Xray, OpenVPN,
 * Cloak, IPsec — are refused, naming what the key holds.
 */
internal fun parseAmneziaServerJson(
    root: JsonObject,
    name: String? = null,
): ServerConfig {
    require(API_KEYS.none { it in root }) { AMNEZIA_PREMIUM_REFUSED }
    val containers = (root["containers"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    require(containers.isNotEmpty()) { "The Amnezia config names no server" }

    val wireGuardFamily = containers.filter { c -> WIREGUARD_PROTOCOL_KEYS.any { c[it] is JsonObject } }
    val defaultName = root.string("defaultContainer")
    val chosen =
        wireGuardFamily.firstOrNull { defaultName != null && it.string("container") == defaultName }
            ?: wireGuardFamily.singleOrNull()
    if (chosen == null) {
        require(wireGuardFamily.isEmpty()) {
            "The Amnezia config holds more than one AmneziaWG or WireGuard server: KVN takes one server per config"
        }
        val found = containers.mapNotNull { it.string("container") }.joinToString(", ").ifEmpty { "nothing" }
        throw IllegalArgumentException(
            "Only AmneziaWG and WireGuard servers can be imported from Amnezia (found: $found)",
        )
    }

    val settings = WIREGUARD_PROTOCOL_KEYS.firstNotNullOf { chosen[it] as? JsonObject }
    val lastConfig =
        when (val raw = settings["last_config"]) {
            is JsonObject -> raw
            is JsonPrimitive -> parseJsonObjectOrNull(raw.content)
            else -> null
        }
    val conf =
        lastConfig?.string("config")
            ?: throw IllegalArgumentException("The Amnezia config holds no client config for its server")
    return parseWireGuardConfig(conf, tag = name ?: root.string("description"))
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
