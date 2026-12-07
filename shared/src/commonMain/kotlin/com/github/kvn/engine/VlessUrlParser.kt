package com.github.kvn.engine

/**
 * Parses a `vless://uuid@host:port?params#tag` URL into a typed [VlessConfig].
 *
 * Supports:
 *  - `security` = `none` | `tls` | `reality` (default: `none`)
 *  - `type`     = `tcp` | `raw` | `xhttp` | absent (default: tcp). Anything else throws.
 *  - `sni`, `fp`, `flow`, `alpn` — optional, copied verbatim.
 *  - `pbk`, `sid` — required when `security=reality`; `pqv` — optional there.
 *  - `path`, `host`, `mode`, `extra` — XHTTP's, all optional.
 *  - `encryption` — VLESS' own, or `none`.
 *  - `fm` — FinalMask, as JSON.
 *
 * Throws [IllegalArgumentException] on malformed input or unsupported transport.
 * Failing loudly is intentional — the parser does not silently fall back.
 */
fun parseVlessUrl(url: String): VlessConfig {
    require(url.startsWith("vless://")) { "Not a vless:// URL" }
    val rest = url.removePrefix("vless://")

    // The name is percent-encoded like the rest of the URL: 3x-ui writes
    // "VLESS+TCP" as `VLESS%2BTCP`, and the other share links decode theirs.
    val (beforeFragment, tag) =
        rest
            .split('#', limit = 2)
            .let { if (it.size == 2) it[0] to percentDecode(it[1]) else it[0] to null }

    val atIdx = beforeFragment.indexOf('@')
    require(atIdx > 0) { "Missing user info (uuid@) in URL" }
    val uuid = beforeFragment.substring(0, atIdx)
    val authorityAndQuery = beforeFragment.substring(atIdx + 1)

    val (authority, query) =
        authorityAndQuery
            .split('?', limit = 2)
            .let { if (it.size == 2) it[0] to it[1] else it[0] to "" }

    val colonIdx = authority.lastIndexOf(':')
    require(colonIdx > 0 && colonIdx < authority.length - 1) {
        "Missing :port in URL"
    }
    val host = authority.substring(0, colonIdx)
    val port =
        authority.substring(colonIdx + 1).toIntOrNull()
            ?: throw IllegalArgumentException("Port is not an integer")

    val params = parseQueryParams(query)

    return VlessConfig(
        uuid = uuid,
        host = host,
        port = port,
        security = parseSecurityParam(params),
        flow = params["flow"],
        sni = params["sni"],
        fingerprint = params["fp"],
        tag = tag,
        xhttp = parseXhttp(params),
        encryption = parseEncryption(params["encryption"]),
        alpn = params["alpn"],
        finalMask = params["fm"]?.takeIf { it.isNotBlank() },
    )
}

private fun parseXhttp(params: Map<String, String>): XhttpTransport? =
    when (val type = params["type"]?.lowercase()) {
        null, "tcp", "raw" -> null
        // splithttp is XHTTP's first name.
        "xhttp", "splithttp" ->
            XhttpTransport(
                path = params["path"].orEmpty(),
                host = params["host"]?.takeIf { it.isNotBlank() },
                mode = XhttpTransport.Mode.of(params["mode"]),
                extra = params["extra"]?.takeIf { it.isNotBlank() },
            )
        else -> throw IllegalArgumentException("Unsupported transport: type=$type (only tcp, raw and xhttp supported)")
    }

/**
 * A single word is a name for no encryption: `none`, or one a panel borrowed
 * from VMess, such as `auto`. Real encryption is several parts joined by dots.
 */
private fun parseEncryption(value: String?): String? = value?.trim()?.takeIf { '.' in it }
