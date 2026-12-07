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
 * SNI: a TLS server validates the name, not the address, so a TLS config
 * without an explicit SNI gets the hostname as one. **Not REALITY**: there
 * the name to send is the camouflage site the server lists in
 * `serverNames`, never the proxy's own hostname — a link that names one
 * carries it in `sni=`, and a link that does not is left without, which
 * shoes accepts (`docs/shoes-engine.md`). A blank SNI counts as absent: a
 * share link with an empty `sni=` parses to `""`, which the generator
 * leaves out, and shoes then verifies the certificate against the host it
 * dials — once that host is the literal, a certificate issued for the
 * hostname alone stops verifying. Hysteria2, SSTP and OpenConnect are always TLS; Shadowsocks and the WireGuard
 * family have no name to keep.
 *
 * XHTTP sends a name in its HTTP requests too, the SNI unless the link has one
 * of its own. Without TLS there is no SNI, so the hostname is kept as that
 * name: a CDN finds the site by it.
 *
 * A link that already names an IP literal, in any spelling, is returned as
 * it is: nothing was resolved, so nothing moves and no SNI is invented.
 * Decided by [isIpLiteral], not by comparing [literal] with [host] — a
 * resolver returns an IPv6 literal expanded, so a compressed `2001:db8::1`
 * in the link would otherwise look like a hostname and become the SNI.
 */
fun ServerConfig.withResolvedHost(literal: String): ServerConfig {
    if (literal == host || isIpLiteral(host)) return this
    val tls = security is ServerConfig.Security.Tls
    return when (this) {
        is VlessConfig ->
            copy(
                host = literal,
                sni = sni.orHost(host.takeIf { tls }),
                xhttp = xhttp?.copy(host = xhttp.host ?: host.takeIf { security is ServerConfig.Security.None }),
            )
        is Hysteria2Config -> copy(host = literal, sni = sni.orHost(host))
        is NaiveProxyConfig -> copy(host = literal, sni = sni.orHost(host.takeIf { tls }))
        is ShadowsocksConfig -> copy(host = literal)
        // Always TLS, and shoes checks the certificate against the SNI.
        is SstpConfig -> copy(host = literal, sni = sni.orHost(host))
        is OpenConnectConfig -> copy(host = literal, sni = sni.orHost(host))
        is WireGuardConfig -> copy(host = literal)
        is AmneziaWgConfig -> copy(host = literal)
    }
}

/** This SNI when it names something, else [host]: see the note on blank SNI above. */
private fun String?.orHost(host: String?): String? = this?.takeIf { it.isNotBlank() } ?: host
