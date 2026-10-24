package com.github.kvn.androidApp.vpn

import java.net.Inet6Address
import java.net.InetAddress

/**
 * How much of the address space the proxy's exclusion route may take.
 *
 * Exists because of one defect: capturing IPv6 into the tunnel meant the
 * proxy's own address started to matter, and the exclusion route was built
 * as `/32` for whatever the resolver returned. On a v6 address that is legal
 * and wrong — a `/32` of IPv6 space is 2^96 addresses, all of them bypassing
 * the tunnel in the clear. See `docs/known-issues-ipv6-leak.md`, "What fix 1
 * broke". Which address to prefer is the shared resolver's decision now
 * (`resolveProxyHost`, IPv4 first); this keeps the half that needs a JVM
 * `InetAddress`.
 */
object ProxyAddress {
    private const val IPV4_HOST_PREFIX = 32
    private const val IPV6_HOST_PREFIX = 128

    /** A single host: `/32` for IPv4, `/128` for IPv6 — never `/32` of the wrong family. */
    fun prefixLength(address: InetAddress): Int = if (address is Inet6Address) IPV6_HOST_PREFIX else IPV4_HOST_PREFIX
}
