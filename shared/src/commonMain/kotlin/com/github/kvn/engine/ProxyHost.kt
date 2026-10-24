package com.github.kvn.engine

/**
 * The literal address the engine must be handed for the proxy, from a
 * hostname or a literal in the link — strict, where [resolveHost] is lenient.
 *
 * Every connect pipeline resolves the proxy before the tunnel is up, excludes
 * that literal from the tunnel, and hands the engine the same literal
 * ([withResolvedHost]). A name that does not resolve must therefore fail
 * here, with the name in the message, rather than travel on as a hostname
 * the daemon refuses with a message about its wire field, or that the engine
 * resolves through the tunnel it is bringing up. IPv4 is preferred by the
 * platform actuals; see `HostResolver.kt` in each.
 *
 * iOS's [resolveHost] is a pass-through today, so this throws for every
 * hostname there: not to be called on iOS until that actual resolves.
 */
suspend fun resolveProxyHost(host: String): String {
    val literal = resolveHost(host)
    check(literal != host || isIpLiteral(host)) { "could not resolve $host" }
    return literal
}
