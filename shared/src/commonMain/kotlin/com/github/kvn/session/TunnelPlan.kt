package com.github.kvn.session

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.ResolverRefusal
import com.github.kvn.engine.SERVER_DNS_ADVERTISED
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.ShoesConfigGenerator
import com.github.kvn.engine.advertisedIps
import com.github.kvn.engine.entry
import com.github.kvn.engine.homeNetworks
import com.github.kvn.engine.isUdpTransport
import com.github.kvn.engine.outerServer
import com.github.kvn.engine.parseShareLink
import com.github.kvn.engine.requirePortHoppingHasLiteralIp
import com.github.kvn.engine.resolveProxyHost
import com.github.kvn.engine.supportsIpv6
import com.github.kvn.engine.usesServerDns
import com.github.kvn.engine.withOuterConfig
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
 * [resolved] (the proxy resolved first). Between the two every platform
 * asks [refusedResolver] whether the chosen DNS would be unreachable, so
 * that rule lands once too. Android needs the TUN descriptor, so the YAML
 * is a function of it ([yaml]) rather than a stored string.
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
    /**
     * The proxy's literal, to keep outside the tunnel; the host as named when
     * nothing resolved it. For a tunnel through another server it is that one's:
     * the device opens no connection to the tunnel's own.
     */
    val excludeAddress: String get() = config.entry.host

    /**
     * The resolver IPs the platform advertises into the tunnel: the stand-in
     * for the server's own DNS where that answers ([usesServerDns]), else the
     * chosen resolver's.
     */
    val dnsServers: List<String>
        get() = if (config.usesServerDns(dns)) listOf(SERVER_DNS_ADVERTISED) else dns.advertisedIps()

    /** The engine config. [tunFd] is the descriptor where the platform hands one over; 0 is the daemon's stand-in. */
    fun yaml(tunFd: Int = 0): String = ShoesConfigGenerator.generate(config, tunFd, dns, carryIpv6)

    /** `name (literal)` when the two differ, else just the one. */
    val named: String get() = if (originalHost == config.host) config.host else "$originalHost (${config.host})"

    /** The home networks the session reaches through the server, for the log; null when none is set. */
    val homeNetworkNote: String?
        get() =
            config.homeNetworks.takeIf { it.isNotEmpty() }?.let { networks ->
                (if (networks.size == 1) "home network " else "home networks ") +
                    networks.joinToString() + " through the tunnel"
            }

    /** One phrase for the engine log, given what the platform offered. */
    fun ipv6Note(platformCarriesIpv6: Boolean): String =
        when {
            carryIpv6 -> "carried"
            platformCarriesIpv6 -> "dropped: the server is not known to carry IPv6"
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
            requirePortHoppingHasLiteralIp(parsed.entry)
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
         * engine as such, the hostname kept as SNI where TLS needs it. A
         * proxy reached over TCP whose name has several addresses gets the
         * first that accepts a connection, not merely the first listed. Throws
         * the lookup's own error for a name that does not resolve. Port
         * hopping needs no check here: the host is a literal by construction.
         *
         * **Not on iOS.** Its `lookupHost` actual throws
         * `UnsupportedOperationException` — the Network Extension resolves
         * the proxy for itself — so an iOS caller gets a failed start, not a
         * plan. iOS uses [of] until a real resolver lands there.
         */
        suspend fun resolved(
            parsed: ServerConfig,
            dns: DnsChoice,
            platformCarriesIpv6: Boolean,
        ): TunnelPlan {
            val outer = parsed.outerServer?.config?.resolved()
            val config = parsed.resolved().let { if (outer == null) it else it.withOuterConfig(outer) }
            return TunnelPlan(
                config = config,
                originalHost = parsed.host,
                dns = dns,
                carryIpv6 = platformCarriesIpv6 && config.supportsIpv6(),
            )
        }

        private suspend fun ServerConfig.resolved(): ServerConfig =
            withResolvedHost(resolveProxyHost(host, port.takeUnless { isUdpTransport }))

        /**
         * Why the chosen DNS cannot be used with this tunnel, or null when it
         * can. An IPv6 resolver is unreachable wherever IPv6 is not carried —
         * the platform's routes drop it, or the server is not known to carry
         * it (`supportsIpv6`) — yet
         * it would be advertised, and every lookup would then fail while the
         * session reports Connected. Decided from the parsed link alone, so
         * it waits on no lookup; the platform publishes it as the start's
         * failure (`VpnState.Error.refusal`), and each surface words it in
         * the user's language. The engine refuses it too (shoesd for its own
         * reason), but names the wire field rather than the setting to change.
         */
        fun refusedResolver(
            parsed: ServerConfig,
            dns: DnsChoice,
            platformCarriesIpv6: Boolean,
        ): ResolverRefusal? {
            val ipv6Resolver = dns.advertisedIps().firstOrNull { ':' in it } ?: return null
            val peerHasIpv6 = parsed.supportsIpv6()
            return when {
                platformCarriesIpv6 && peerHasIpv6 -> null
                peerHasIpv6 -> ResolverRefusal(ipv6Resolver, ResolverRefusal.Reason.PLATFORM_DROPS_IPV6)
                else -> ResolverRefusal(ipv6Resolver, ResolverRefusal.Reason.PEER_HAS_NO_IPV6)
            }
        }
    }
}
