package com.github.kvn.engine

/**
 * Common interface for all proxy protocol configs.
 *
 * Each protocol has its own data class implementing this interface.
 * The sealed interface ensures exhaustive when-matching.
 */
sealed interface ServerConfig {
    val host: String
    val port: Int
    val tag: String?
    val security: Security

    sealed class Security {
        data object None : Security()
        data object Tls : Security()
        data class Reality(val publicKey: String, val shortId: String) : Security()
    }
}

/**
 * VMess server profile.
 *
 * VMess uses UUID for authentication and supports multiple encryption ciphers.
 * alterId should be 0 for VMess AEAD (modern, recommended).
 */
data class VmessConfig(
    val uuid: String,
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security = ServerConfig.Security.None,
    val alterId: Int = 0,
    val cipher: String = "auto",   // auto, aes-128-gcm, chacha20-poly1305, none
    val sni: String? = null,
    val fingerprint: String? = null,
    override val tag: String? = null,
) : ServerConfig

/**
 * Trojan server profile.
 *
 * Trojan uses a password for authentication. Defaults to TLS security.
 */
data class TrojanConfig(
    val password: String,
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security = ServerConfig.Security.Tls,
    val sni: String? = null,
    val fingerprint: String? = null,
    override val tag: String? = null,
) : ServerConfig

/**
 * Shadowsocks server profile.
 *
 * Shadowsocks uses a cipher + password combination. SS2022 ciphers
 * (blake3 variants) are recommended for replay protection.
 */
data class ShadowsocksConfig(
    val method: String,   // e.g. "aes-256-gcm", "chacha20-ietf-poly1305", "2022-blake3-aes-256-gcm"
    val password: String,
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security = ServerConfig.Security.None,
    override val tag: String? = null,
) : ServerConfig {
    companion object {
        val SUPPORTED_CIPHERS = setOf(
            "aes-128-gcm",
            "aes-256-gcm",
            "chacha20-ietf-poly1305",
            "2022-blake3-aes-128-gcm",
            "2022-blake3-aes-256-gcm",
            "2022-blake3-chacha20-ietf-poly1305",
        )
    }
}
