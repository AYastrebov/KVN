package com.github.kvn.engine

import kotlinx.coroutines.CancellationException

/**
 * Every address [host] resolves to, as literals, in the resolver's order.
 * Throws what the platform's lookup throws — an unknown host, no network —
 * and lets cancellation through; the callers decide how lenient to be.
 * Blocking lookups run on an IO dispatcher inside the actual.
 *
 * iOS has no actual that resolves: it throws [UnsupportedOperationException],
 * which [resolveHost] turns into a pass-through (Ktor and the Network
 * Extension resolve for themselves there) and [resolveProxyHost] surfaces.
 */
internal expect suspend fun lookupHost(host: String): List<String>

/**
 * The first IPv4 literal among [literals], else the first literal, else null.
 *
 * A dual-stack name's AAAA record often comes first (RFC 6724), and a v6
 * proxy address is one the tunnel's exclusion route then has to carry for —
 * the desktop daemon refuses it outright — while v4 costs nothing. Pure, so
 * the choice is tested on every target without a resolver.
 */
internal fun preferIpv4(literals: List<String>): String? = literals.firstOrNull { ':' !in it } ?: literals.firstOrNull()

/**
 * Resolve [host] to an IP literal, leniently. Called by [LatencyProbe]
 * before timing the TCP connect, so DNS variance doesn't pollute the
 * measurement.
 *
 * Returns the original [host] if resolution failed or isn't supported on the
 * platform — Ktor's connect will then fall back to its own resolver and the
 * probe will surface DNS errors as `Dead` from the `connect` call.
 * Cancellation is never swallowed.
 */
internal suspend fun resolveHost(host: String): String =
    runCatching { preferIpv4(lookupHost(host)) ?: host }
        .onFailure { if (it is CancellationException) throw it }
        .getOrDefault(host)
