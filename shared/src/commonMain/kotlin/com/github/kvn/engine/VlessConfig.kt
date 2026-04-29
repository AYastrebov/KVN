package com.github.kvn.engine

/**
 * Minimal typed representation of a VLESS server profile.
 *
 * Covers VLESS over TCP with security = none / tls / reality. Other transports
 * (ws, grpc, h2, …) are intentionally not modeled — the URL parser rejects them
 * with `IllegalArgumentException` so we never silently fall back.
 *
 * The [fingerprint] (uTLS fp from share links) is parsed from the URL but not
 * emitted in the shoes config: shoes uses rustls and has no uTLS-equivalent.
 */
data class VlessConfig(
    val uuid: String,
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security,
    val flow: String? = null,        // e.g. "xtls-rprx-vision"
    val sni: String? = null,
    val fingerprint: String? = null, // uTLS fp, e.g. "chrome" — parsed only
    override val tag: String? = null,
) : ServerConfig {
    // Backward-compatible type aliases for existing code that uses VlessConfig.Security.*
    @Suppress("unused")
    object Security {
        val None = ServerConfig.Security.None
        val Tls = ServerConfig.Security.Tls
        fun Reality(publicKey: String, shortId: String) =
            ServerConfig.Security.Reality(publicKey, shortId)
    }
}
