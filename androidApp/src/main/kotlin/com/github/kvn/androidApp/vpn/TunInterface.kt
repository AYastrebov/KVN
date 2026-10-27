package com.github.kvn.androidApp.vpn

/** One address assigned to the TUN interface. */
data class TunAddress(
    val address: String,
    val prefixLength: Int,
)

/** One route installed into the TUN interface. */
data class TunRoute(
    val address: String,
    val prefixLength: Int,
)

/**
 * What the tunnel interface is given: its addresses and the routes it captures.
 *
 * Pulled out of [KVNVpnService] because `VpnService.Builder` cannot be built in
 * a unit test, and the property that matters here is not how the builder is
 * called but *what it is told* — specifically that both address families are
 * covered.
 *
 * `VpnService` captures only what its route table covers. A tunnel with an
 * IPv4 default route and no IPv6 route does not block IPv6; it ignores it, and
 * ignored traffic leaves over the physical interface carrying the device's real
 * address. On a dual-stack network — most carriers and most home ISPs — that is
 * the common path rather than the rare one, because Happy Eyeballs prefers v6
 * where it is available. The result is a tunnel that reports Connected while
 * disclosing the exit IP, which is the single thing this project exists to
 * prevent.
 *
 * So v6 is captured rather than left alone, and carried: the generated shoes
 * config (`carryIpv6 = true` in `KVNVpnService`) proxies v6 destinations like
 * v4 — the destination travels inside the protocol, so the proxy needs no v6
 * of its own, only v6 egress. From 2026-10-06 to 2026-10-24 the config dropped
 * v6 instead, with a `::/0` block rule; carrying is the end state the
 * known-issues doc named.
 *
 * See `docs/known-issues-ipv6-leak.md`.
 */
object TunInterface {
    /** `10.0.0.2/24`, matching the `netmask: 255.255.255.0` in the generated config. */
    private const val IPV4_PREFIX_LENGTH = 24

    /** A /64, the standard single-subnet size for IPv6. */
    private const val IPV6_PREFIX_LENGTH = 64

    /** A default route, for either family. */
    private const val DEFAULT_ROUTE_PREFIX = 0

    /** The tunnel's IPv4 address. Matches the `address` in the generated shoes config. */
    val ipv4: TunAddress = TunAddress("10.0.0.2", IPV4_PREFIX_LENGTH)

    /**
     * The tunnel's IPv6 address. A unique-local address, which is deliberately
     * inside the `fc00::/7` range the config already blocks: it is a handle for
     * the interface, never a source address anything should reach the internet
     * from.
     */
    val ipv6: TunAddress = TunAddress("fd00::2", IPV6_PREFIX_LENGTH)

    /** Default routes for both families — the whole point of this object. */
    val routes: List<TunRoute> =
        listOf(
            TunRoute("0.0.0.0", DEFAULT_ROUTE_PREFIX),
            TunRoute("::", DEFAULT_ROUTE_PREFIX),
        )

    const val MTU: Int = 9000

    /**
     * Unmetered, so the tunnel inherits meteredness from the network under it.
     * A VPN of an app targeting Q or later is metered by default, which made
     * every app behind it hold back backups and downloads even on Wi-Fi.
     * Which network is under it: see `AndroidTunnelEngine`.
     */
    const val METERED: Boolean = false

    /** Every address the interface is assigned, in the order the builder adds them. */
    val addresses: List<TunAddress> = listOf(ipv4, ipv6)
}
