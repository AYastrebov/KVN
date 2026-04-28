package com.github.kvn.engine

/**
 * Parses a `vless://uuid@host:port?params#tag` URL into a typed [VlessConfig].
 *
 * Supports:
 *  - `security` = `none` | `tls` | `reality` (default: `none`)
 *  - `type`     = `tcp` | `raw` | absent (default: tcp). Anything else throws.
 *  - `sni`, `fp`, `flow` — optional, copied verbatim.
 *  - `pbk`, `sid` — required when `security=reality`.
 *
 * Throws [IllegalArgumentException] on malformed input or unsupported transport.
 * Failing loudly is intentional — the parser does not silently fall back.
 */
fun parseVlessUrl(url: String): VlessConfig {
    require(url.startsWith("vless://")) { "Not a vless:// URL" }
    val rest = url.removePrefix("vless://")

    val (beforeFragment, tag) = rest.split('#', limit = 2)
        .let { if (it.size == 2) it[0] to it[1] else it[0] to null }

    val atIdx = beforeFragment.indexOf('@')
    require(atIdx > 0) { "Missing user info (uuid@) in URL" }
    val uuid = beforeFragment.substring(0, atIdx)
    val authorityAndQuery = beforeFragment.substring(atIdx + 1)

    val (authority, query) = authorityAndQuery.split('?', limit = 2)
        .let { if (it.size == 2) it[0] to it[1] else it[0] to "" }

    val colonIdx = authority.lastIndexOf(':')
    require(colonIdx > 0 && colonIdx < authority.length - 1) {
        "Missing :port in URL"
    }
    val host = authority.substring(0, colonIdx)
    val port = authority.substring(colonIdx + 1).toIntOrNull()
        ?: throw IllegalArgumentException("Port is not an integer")

    val params: Map<String, String> = if (query.isEmpty()) emptyMap() else {
        query.split('&').mapNotNull { kv ->
            val eq = kv.indexOf('=')
            if (eq <= 0) null else kv.substring(0, eq) to kv.substring(eq + 1)
        }.toMap()
    }

    val type = params["type"]?.lowercase()
    require(type == null || type == "tcp" || type == "raw") {
        "Unsupported transport: type=$type (only tcp/raw supported)"
    }

    val security = when (params["security"]?.lowercase()) {
        null, "", "none" -> VlessConfig.Security.None
        "tls"            -> VlessConfig.Security.Tls
        "reality"        -> {
            val pbk = params["pbk"]
                ?: throw IllegalArgumentException("REALITY requires pbk")
            val sid = params["sid"]
                ?: throw IllegalArgumentException("REALITY requires sid")
            VlessConfig.Security.Reality(publicKey = pbk, shortId = sid)
        }
        else -> throw IllegalArgumentException(
            "Unsupported security: ${params["security"]}"
        )
    }

    return VlessConfig(
        uuid = uuid,
        host = host,
        port = port,
        security = security,
        flow = params["flow"],
        sni = params["sni"],
        fingerprint = params["fp"],
        tag = tag,
    )
}
