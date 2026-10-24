package com.github.kvn.engine

/**
 * This config with [literal] as the address the engine dials, and the
 * original hostname kept where a TLS handshake still needs it.
 *
 * Every platform resolves the proxy's hostname itself before the tunnel is
 * up, excludes that literal from the tunnel, and must then hand the engine
 * the *same* literal: a hostname in the engine's config makes it resolve
 * the name on its own, through a system resolver that already points into
 * the tunnel, and a dual-stack answer may be the v6 address nothing
 * excluded — the handshake then goes into the tunnel it is meant to carry.
 * Found on 2026-10-24 with an AmneziaWG peer named by hostname on desktop.
 *
 * SNI: a TLS or REALITY server validates the name, not the address, so a
 * config without an explicit SNI gets the hostname as one. Hysteria2 is
 * always TLS; Shadowsocks, mieru and the WireGuard family have no name to
 * keep. A [literal] equal to [host] (the link already named one) changes
 * nothing, SNI included.
 */
fun ServerConfig.withResolvedHost(literal: String): ServerConfig {
    if (literal == host) return this
    val named = security !is ServerConfig.Security.None
    return when (this) {
        is VlessConfig -> copy(host = literal, sni = sni ?: host.takeIf { named })
        is Hysteria2Config -> copy(host = literal, sni = sni ?: host)
        is NaiveProxyConfig -> copy(host = literal, sni = sni ?: host.takeIf { named })
        is ShadowsocksConfig -> copy(host = literal)
        is MieruConfig -> copy(host = literal)
        is WireGuardConfig -> copy(host = literal)
        is AmneziaWgConfig -> copy(host = literal)
    }
}
