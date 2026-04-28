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
    val host: String,
    val port: Int,
    val security: Security,
    val flow: String? = null,        // e.g. "xtls-rprx-vision"
    val sni: String? = null,
    val fingerprint: String? = null, // uTLS fp, e.g. "chrome" — parsed only
    val tag: String? = null,         // URL fragment label
) {
    sealed class Security {
        data object None : Security()
        data object Tls  : Security()
        data class  Reality(val publicKey: String, val shortId: String) : Security()
    }
}
