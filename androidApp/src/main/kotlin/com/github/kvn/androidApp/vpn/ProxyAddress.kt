package com.github.kvn.androidApp.vpn

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Which address the proxy is reached at, and how much of the address space
 * its exclusion route may take.
 *
 * Both answers exist because of one defect. Capturing IPv6 into the tunnel
 * (the leak fix in `TunInterface`) meant the proxy's own address started to
 * matter: `InetAddress.getByName` on a dual-stack network returns the AAAA
 * answer under RFC 6724, and the exclusion route was built as `/32` for
 * whatever came back. On a v6 address that is legal and wrong — a `/32` of
 * IPv6 space is 2^96 addresses, all of them bypassing the tunnel in the
 * clear. See `docs/known-issues-ipv6-leak.md`, "What fix 1 broke".
 *
 * [resolve] prefers IPv4 because the tunnel drops v6 anyway, so a v4 proxy
 * address is the one that costs nothing; v6 is used only when it is all
 * there is. [prefixLength] is a host route in either family. Pure, and
 * lookup-injectable, so each half has a test.
 */
object ProxyAddress {
    private const val IPV4_HOST_PREFIX = 32
    private const val IPV6_HOST_PREFIX = 128

    /** Among the resolver's answers, the first IPv4 one, else the first at all. */
    fun choose(candidates: List<InetAddress>): InetAddress? =
        candidates.firstOrNull { it is Inet4Address } ?: candidates.firstOrNull()

    /**
     * Resolves [host] — a name or a literal — preferring IPv4. Throws what
     * the lookup throws, so the caller can name the host in its error.
     */
    fun resolve(
        host: String,
        lookup: (String) -> Array<InetAddress> = InetAddress::getAllByName,
    ): InetAddress = checkNotNull(choose(lookup(host).toList())) { "no address for $host" }

    /** A single host: `/32` for IPv4, `/128` for IPv6 — never `/32` of the wrong family. */
    fun prefixLength(address: InetAddress): Int = if (address is Inet6Address) IPV6_HOST_PREFIX else IPV4_HOST_PREFIX
}
