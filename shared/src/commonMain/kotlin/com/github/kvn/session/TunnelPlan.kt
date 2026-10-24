package com.github.kvn.session

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.ShoesConfigGenerator
import com.github.kvn.engine.advertisedIps
import com.github.kvn.engine.parseShareLink
import com.github.kvn.engine.requirePortHoppingHasLiteralIp
import com.github.kvn.engine.resolveProxyHost
import com.github.kvn.engine.supportsIpv6
import com.github.kvn.engine.withResolvedHost

/**
 * Everything a platform needs to bring a tunnel up for one share link, made
 * once: the config the engine dials (host resolved to a literal where the
 * platform resolves), the YAML for it, the address to exclude from the
 * tunnel, the resolvers to advertise, and whether IPv6 is carried.
 *
 * Replaces the three copies of this pipeline the apps used to carry —
 * `DesktopVpnController.prepare`, `KVNVpnService.runConnect`,
 * `IosVpnController.start` — so a rule lands once: the resolved-literal rule
 * (`withResolvedHost`), the peer's say on IPv6 (`supportsIpv6`), the
 * port-hopping literal requirement.
 *
 * Built in two steps so a platform can look at the parsed link before the
 * one step that touches the network: [parse], then [of] (no lookup) or
 * [resolved] (the proxy resolved first). Desktop refuses an IPv6 resolver
 * from the parsed link before resolving; Android needs the TUN descriptor,
 * so the YAML is a function of it ([yaml]) rather than a stored string.
 */
class TunnelPlan private constructor(
    /** What the engine dials: the link's config, host replaced by the resolved literal where resolved. */
    val config: ServerConfig,
    /** What the link said the host was, for a log line that names both. */
    val originalHost: String,
    val dns: DnsChoice,
    /** IPv6 proxied like IPv4 (the platform routes it in *and* the peer can deliver it), else captured and dropped. */
    val carryIpv6: Boolean,
) {
    /** The proxy's literal, to keep outside the tunnel; the host as named when nothing resolved it. */
    val excludeAddress: String get() = config.host

    /** The resolver IPs the platform advertises into the tunnel. */
    val dnsServers: List<String> get() = dns.advertisedIps()

    /** The engine config. [tunFd] is the descriptor where the platform hands one over; 0 is the daemon's stand-in. */
    fun yaml(tunFd: Int = 0): String = ShoesConfigGenerator.generate(config, tunFd, dns, carryIpv6)

    /** `name (literal)` when the two differ, else just the one. */
    val named: String get() = if (originalHost == config.host) config.host else "$originalHost (${config.host})"

    /** One phrase for the engine log, given what the platform offered. */
    fun ipv6Note(platformCarriesIpv6: Boolean): String =
        when {
            carryIpv6 -> "carried"
            platformCarriesIpv6 -> "dropped: the peer has no IPv6 side"
            else -> "dropped by the platform's routes"
        }

    companion object {
        /** The link as a config, or a throw naming what is wrong with it. No network. */
        fun parse(shareLink: String): ServerConfig = parseShareLink(shareLink)

        /**
         * A plan for [parsed] without resolving anything: the engine gets the
         * host as named. For a platform whose engine resolves for itself (iOS)
         * or a caller that resolved already. Port hopping needs a literal in
         * the link here, since nothing will make one.
         */
        fun of(
            parsed: ServerConfig,
            dns: DnsChoice,
            platformCarriesIpv6: Boolean,
        ): TunnelPlan {
            requirePortHoppingHasLiteralIp(parsed)
            return TunnelPlan(
                config = parsed,
                originalHost = parsed.host,
                dns = dns,
                carryIpv6 = platformCarriesIpv6 && parsed.supportsIpv6(),
            )
        }

        /**
         * A plan with the proxy resolved to the literal the platform will
         * exclude (`resolveProxyHost`, IPv4 first, strict) and handed to the
         * engine as such, the hostname kept as SNI where TLS needs it. Throws
         * the lookup's own error for a name that does not resolve.
         */
        suspend fun resolved(
            parsed: ServerConfig,
            dns: DnsChoice,
            platformCarriesIpv6: Boolean,
        ): TunnelPlan {
            val config = parsed.withResolvedHost(resolveProxyHost(parsed.host))
            requirePortHoppingHasLiteralIp(config)
            return TunnelPlan(
                config = config,
                originalHost = parsed.host,
                dns = dns,
                carryIpv6 = platformCarriesIpv6 && config.supportsIpv6(),
            )
        }
    }
}
