package com.github.kvn.engine

/**
 * Stands for the DNS servers an SSTP or OpenConnect server gives with its
 * session (shoes' `session_dns_alias`): a connection through the session to
 * this address on port 53 goes to them. TEST-NET-1 (RFC 5737), so it is no
 * real host's address, and it never leaves the session.
 */
internal const val SERVER_DNS_ALIAS = "192.0.2.53"

/**
 * The resolver apps are told about while the server's DNS answers. Inside the
 * TUN's own /24 and private, so the private-range block refuses at once what
 * is not plain DNS: Android's automatic Private DNS and Chrome try DoT and DoH
 * on the advertised address first, and fall back to port 53 when that fails.
 * Port 53 to any address is answered by shoes (`dns_hijack`), not routed.
 */
const val SERVER_DNS_ADVERTISED = "10.0.0.1"

/**
 * Whether the tunnel resolves through the server's own DNS: an SSTP or
 * OpenConnect server, with the DNS setting left at [DnsChoice.Default]. A
 * router's routing by domain needs the client to ask the router; any other
 * DNS choice is an override and is used as before.
 *
 * Only with the server at a literal address. shoes resolves the server's name
 * with the same DNS, which would need the session it is opening; Android and
 * desktop hand the engine a literal (`TunnelPlan.resolved`), iOS the name.
 */
fun ServerConfig.usesServerDns(dns: DnsChoice): Boolean =
    (this is SstpConfig || this is OpenConnectConfig) && dns == DnsChoice.Default && isIpLiteral(host)
