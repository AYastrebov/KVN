package com.github.kvn.engine

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Parses any supported share link or config into a [ServerConfig].
 *
 * Supported formats:
 * - Share links: `vless://`, `vmess://`, `trojan://`, `ss://`, `naive+https://`
 * - WireGuard/AmneziaWG INI config (starts with `[Interface]`)
 *
 * Throws [IllegalArgumentException] on malformed or unsupported input.
 */
fun parseShareLink(link: String): ServerConfig {
    val trimmed = link.trim()
    return when {
        trimmed.startsWith("vless://")  -> parseVlessUrl(trimmed)
        trimmed.startsWith("vmess://")  -> parseVmessUrl(trimmed)
        trimmed.startsWith("trojan://") -> parseTrojanUrl(trimmed)
        trimmed.startsWith("ss://")     -> parseShadowsocksUrl(trimmed)
        trimmed.startsWith("naive+https://") -> parseNaiveProxyUrl(trimmed)
        trimmed.startsWith("[Interface]", ignoreCase = true) -> parseWireGuardConfig(trimmed)
        else -> throw IllegalArgumentException(
            "Unsupported protocol or config format"
        )
    }
}

// ---------- VMess ----------

/**
 * Parses a VMess share link. Supports two formats:
 * 1. `vmess://base64({v:2, ps:..., add:..., port:..., id:..., ...})`  (standard)
 * 2. `vmess://uuid@host:port?params#tag`  (URI style, less common)
 */
@OptIn(ExperimentalEncodingApi::class)
fun parseVmessUrl(url: String): VmessConfig {
    require(url.startsWith("vmess://")) { "Not a vmess:// URL" }
    val payload = url.removePrefix("vmess://")

    // If it contains '@', treat as URI style
    if ('@' in payload.substringBefore('#')) {
        return parseVmessUri(payload)
    }

    // Otherwise, it's base64-encoded JSON
    val json = try {
        Base64.decode(payload.substringBefore('#')).decodeToString()
    } catch (e: Exception) {
        throw IllegalArgumentException("Invalid base64 in vmess:// URL: ${e.message}")
    }

    val fields = parseSimpleJson(json)
    val host = fields["add"] ?: throw IllegalArgumentException("VMess JSON missing 'add' (host)")
    val port = (fields["port"] ?: "443").toIntOrNull()
        ?: throw IllegalArgumentException("VMess port is not an integer")

    val securityParam = fields["tls"]?.lowercase()
    val security = when (securityParam) {
        null, "", "none" -> ServerConfig.Security.None
        "tls" -> ServerConfig.Security.Tls
        else -> ServerConfig.Security.None
    }

    return VmessConfig(
        uuid = fields["id"] ?: throw IllegalArgumentException("VMess JSON missing 'id'"),
        host = host,
        port = port,
        security = security,
        alterId = (fields["aid"] ?: "0").toIntOrNull() ?: 0,
        cipher = fields["scy"] ?: "auto",
        sni = fields["sni"],
        fingerprint = fields["fp"],
        tag = fields["ps"] ?: url.substringAfter('#', "").takeIf { it.isNotEmpty() },
    )
}

private fun parseVmessUri(payload: String): VmessConfig {
    val (beforeFragment, tag) = payload.split('#', limit = 2)
        .let { if (it.size == 2) it[0] to it[1] else it[0] to null }

    val atIdx = beforeFragment.indexOf('@')
    require(atIdx > 0) { "Missing user info in VMess URI" }
    val uuid = beforeFragment.substring(0, atIdx)
    val rest = beforeFragment.substring(atIdx + 1)

    val (authority, query) = rest.split('?', limit = 2)
        .let { if (it.size == 2) it[0] to it[1] else it[0] to "" }

    val (host, port) = parseAuthority(authority)
    val params = parseQueryParams(query)

    return VmessConfig(
        uuid = uuid,
        host = host,
        port = port,
        security = parseSecurityParam(params),
        cipher = params["encryption"] ?: "auto",
        sni = params["sni"],
        fingerprint = params["fp"],
        tag = tag,
    )
}

// ---------- Trojan ----------

/**
 * Parses: `trojan://password@host:port?security=tls&sni=...&type=tcp#tag`
 * Defaults to TLS security if not specified (Trojan standard).
 */
fun parseTrojanUrl(url: String): TrojanConfig {
    require(url.startsWith("trojan://")) { "Not a trojan:// URL" }
    val rest = url.removePrefix("trojan://")

    val (beforeFragment, tag) = rest.split('#', limit = 2)
        .let { if (it.size == 2) it[0] to it[1] else it[0] to null }

    val atIdx = beforeFragment.indexOf('@')
    require(atIdx > 0) { "Missing password in Trojan URL" }
    val password = beforeFragment.substring(0, atIdx)
    val authorityAndQuery = beforeFragment.substring(atIdx + 1)

    val (authority, query) = authorityAndQuery.split('?', limit = 2)
        .let { if (it.size == 2) it[0] to it[1] else it[0] to "" }

    val (host, port) = parseAuthority(authority)
    val params = parseQueryParams(query)

    val type = params["type"]?.lowercase()
    require(type == null || type == "tcp" || type == "raw") {
        "Unsupported transport: type=$type"
    }

    // Trojan defaults to TLS if security is not explicitly "none"
    val security = when (params["security"]?.lowercase()) {
        "none" -> ServerConfig.Security.None
        "reality" -> {
            val pbk = params["pbk"] ?: throw IllegalArgumentException("REALITY requires pbk")
            val sid = params["sid"] ?: throw IllegalArgumentException("REALITY requires sid")
            ServerConfig.Security.Reality(publicKey = pbk, shortId = sid)
        }
        else -> ServerConfig.Security.Tls // default for Trojan
    }

    return TrojanConfig(
        password = password,
        host = host,
        port = port,
        security = security,
        sni = params["sni"],
        fingerprint = params["fp"],
        tag = tag,
    )
}

// ---------- Shadowsocks ----------

/**
 * Parses Shadowsocks share links in two formats:
 * 1. SIP002: `ss://base64(method:password)@host:port#tag`
 * 2. Legacy: `ss://base64(method:password@host:port)#tag`
 */
@OptIn(ExperimentalEncodingApi::class)
fun parseShadowsocksUrl(url: String): ShadowsocksConfig {
    require(url.startsWith("ss://")) { "Not an ss:// URL" }
    val rest = url.removePrefix("ss://")

    val (beforeFragment, tag) = rest.split('#', limit = 2)
        .let { if (it.size == 2) it[0] to percentDecode(it[1]) else it[0] to null }

    return if ('@' in beforeFragment) {
        // SIP002 format: base64(method:password)@host:port
        parseShadowsocksSip002(beforeFragment, tag)
    } else {
        // Legacy format: base64(method:password@host:port)
        parseShadowsocksLegacy(beforeFragment, tag)
    }
}

@OptIn(ExperimentalEncodingApi::class)
private fun parseShadowsocksSip002(encoded: String, tag: String?): ShadowsocksConfig {
    val atIdx = encoded.indexOf('@')
    val userInfoBase64 = encoded.substring(0, atIdx)
    val hostPort = encoded.substring(atIdx + 1)

    val userInfo = try {
        Base64.decode(padBase64(userInfoBase64)).decodeToString()
    } catch (e: Exception) {
        throw IllegalArgumentException("Invalid base64 in ss:// userinfo: ${e.message}")
    }

    val colonIdx = userInfo.indexOf(':')
    require(colonIdx > 0) { "Invalid method:password format in ss:// URL" }
    val method = userInfo.substring(0, colonIdx)
    val password = userInfo.substring(colonIdx + 1)

    val (host, port) = parseAuthority(hostPort)

    return ShadowsocksConfig(
        method = method,
        password = password,
        host = host,
        port = port,
        tag = tag,
    )
}

@OptIn(ExperimentalEncodingApi::class)
private fun parseShadowsocksLegacy(encoded: String, tag: String?): ShadowsocksConfig {
    val decoded = try {
        Base64.decode(padBase64(encoded)).decodeToString()
    } catch (e: Exception) {
        throw IllegalArgumentException("Invalid base64 in ss:// legacy URL: ${e.message}")
    }

    val atIdx = decoded.indexOf('@')
    require(atIdx > 0) { "Invalid format: missing @ in decoded ss:// URL" }
    val methodPassword = decoded.substring(0, atIdx)
    val hostPort = decoded.substring(atIdx + 1)

    val colonIdx = methodPassword.indexOf(':')
    require(colonIdx > 0) { "Invalid method:password in ss:// URL" }
    val method = methodPassword.substring(0, colonIdx)
    val password = methodPassword.substring(colonIdx + 1)

    val (host, port) = parseAuthority(hostPort)

    return ShadowsocksConfig(
        method = method,
        password = password,
        host = host,
        port = port,
        tag = tag,
    )
}

// ---------- NaiveProxy ----------

/**
 * Parses NaiveProxy share links: `naive+https://username:password@host:port#tag`
 */
fun parseNaiveProxyUrl(url: String): NaiveProxyConfig {
    require(url.startsWith("naive+https://")) { "Not a naive+https:// URL" }
    val rest = url.removePrefix("naive+https://")

    val (beforeFragment, tag) = rest.split('#', limit = 2)
        .let { if (it.size == 2) it[0] to percentDecode(it[1]) else it[0] to null }

    val atIdx = beforeFragment.indexOf('@')
    require(atIdx > 0) { "Missing credentials in naive+https:// URL" }

    val userInfo = beforeFragment.substring(0, atIdx)
    val colonIdx = userInfo.indexOf(':')
    require(colonIdx > 0) { "Missing password in naive+https:// URL" }
    val username = percentDecode(userInfo.substring(0, colonIdx))
    val password = percentDecode(userInfo.substring(colonIdx + 1))

    val (host, port) = parseAuthority(beforeFragment.substring(atIdx + 1))

    return NaiveProxyConfig(
        username = username,
        password = password,
        host = host,
        port = port,
        sni = host,
        tag = tag,
    )
}

// ---------- Shared helpers ----------

/** Parses host:port from an authority string. Handles IPv6 brackets. */
internal fun parseAuthority(authority: String): Pair<String, Int> {
    val colonIdx = authority.lastIndexOf(':')
    require(colonIdx > 0 && colonIdx < authority.length - 1) { "Missing :port in authority" }
    val host = authority.substring(0, colonIdx).removeSurrounding("[", "]")
    val port = authority.substring(colonIdx + 1).toIntOrNull()
        ?: throw IllegalArgumentException("Port is not an integer")
    return host to port
}

/** Parses query string into a map. */
internal fun parseQueryParams(query: String): Map<String, String> {
    if (query.isEmpty()) return emptyMap()
    return query.split('&').mapNotNull { kv ->
        val eq = kv.indexOf('=')
        if (eq <= 0) null else kv.substring(0, eq) to percentDecode(kv.substring(eq + 1))
    }.toMap()
}

/** Parses security/pbk/sid from query params — shared by VLESS, VMess, Trojan. */
internal fun parseSecurityParam(params: Map<String, String>): ServerConfig.Security {
    return when (params["security"]?.lowercase()) {
        null, "", "none" -> ServerConfig.Security.None
        "tls" -> ServerConfig.Security.Tls
        "reality" -> {
            val pbk = params["pbk"] ?: throw IllegalArgumentException("REALITY requires pbk")
            val sid = params["sid"] ?: throw IllegalArgumentException("REALITY requires sid")
            ServerConfig.Security.Reality(publicKey = pbk, shortId = sid)
        }
        else -> throw IllegalArgumentException("Unsupported security: ${params["security"]}")
    }
}

/** Minimal percent-decoding for URL fragments and query values. */
internal fun percentDecode(s: String): String = buildString {
    var i = 0
    while (i < s.length) {
        if (s[i] == '%' && i + 2 < s.length) {
            val hex = s.substring(i + 1, i + 3)
            val code = hex.toIntOrNull(16)
            if (code != null) {
                append(code.toChar())
                i += 3
                continue
            }
        } else if (s[i] == '+') {
            append(' ')
            i++
            continue
        }
        append(s[i])
        i++
    }
}

/**
 * Minimal JSON field extractor for VMess base64 payloads.
 * Only handles flat string/number fields — no nesting, no arrays.
 */
private fun parseSimpleJson(json: String): Map<String, String> {
    val result = mutableMapOf<String, String>()
    // Match "key":"value" or "key":number patterns
    val pattern = Regex(""""(\w+)"\s*:\s*"?([^",}\]]*)"?""")
    for (match in pattern.findAll(json)) {
        val key = match.groupValues[1]
        val value = match.groupValues[2].trim()
        if (value.isNotEmpty()) result[key] = value
    }
    return result
}

/** Pads base64 string with '=' to make length a multiple of 4. */
private fun padBase64(s: String): String {
    val pad = (4 - s.length % 4) % 4
    return s + "=".repeat(pad)
}
