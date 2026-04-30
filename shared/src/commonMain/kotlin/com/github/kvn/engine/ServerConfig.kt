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
/**
 * WireGuard tunnel profile.
 *
 * Standard WireGuard — no obfuscation. Uses X25519 key exchange.
 * All keys are base64-encoded 32-byte values.
 */
data class WireGuardConfig(
    val privateKey: String,
    val peerPublicKey: String,
    val presharedKey: String? = null,
    val localAddresses: List<String>, // e.g. ["10.0.0.2/32"]
    val allowedIps: List<String> = listOf("0.0.0.0/0", "::/0"),
    val persistentKeepalive: Int? = 25,
    val mtu: Int = 1280,
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security = ServerConfig.Security.None,
    override val tag: String? = null,
) : ServerConfig

/**
 * AmneziaWG 2.0 tunnel profile.
 *
 * Extends WireGuard with obfuscation: junk packets, padding, header
 * remapping. The `awg` params must match the server configuration.
 */
data class AmneziaWgConfig(
    val privateKey: String,
    val peerPublicKey: String,
    val presharedKey: String? = null,
    val localAddresses: List<String>,
    val allowedIps: List<String> = listOf("0.0.0.0/0", "::/0"),
    val persistentKeepalive: Int? = 25,
    val mtu: Int = 1280,
    // AmneziaWG 2.0 obfuscation parameters
    val jc: Int = 0,       // junk packet count
    val jmin: Int = 0,     // min junk size
    val jmax: Int = 0,     // max junk size
    val s1: Int = 0,       // padding for msg type 1
    val s2: Int = 0,       // padding for msg type 2
    val s3: Int = 0,       // padding for msg type 3
    val s4: Int = 0,       // padding for msg type 4
    val h1: String,        // header range 1 (required, e.g. "1000000-1000999")
    val h2: String,        // header range 2
    val h3: String,        // header range 3
    val h4: String,        // header range 4
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security = ServerConfig.Security.None,
    override val tag: String? = null,
) : ServerConfig

/**
 * NaiveProxy server profile.
 *
 * NaiveProxy uses HTTP/2 CONNECT with padding for censorship resistance.
 * Requires TLS with ALPN "h2". Authentication via HTTP Basic Auth.
 */
data class NaiveProxyConfig(
    val username: String,
    val password: String,
    override val host: String,
    override val port: Int,
    override val security: ServerConfig.Security = ServerConfig.Security.Tls,
    val sni: String? = null,
    override val tag: String? = null,
) : ServerConfig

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
