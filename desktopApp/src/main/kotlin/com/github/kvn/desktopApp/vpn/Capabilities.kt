package com.github.kvn.desktopApp.vpn

/**
 * The daemon's `Hello.capabilities` entry that says IPv6 is routed into the
 * tunnel rather than rejected at the routing table. With it, the controller
 * generates a config that proxies v6; without it, one that drops v6, because
 * proxying packets the daemon's own routes never deliver would be a lie
 * about what the tunnel does. See `docs/superpowers/specs/2026-10-24-desktop-ipv6-design.md`.
 */
const val CAPABILITY_IPV6 = "ipv6"
