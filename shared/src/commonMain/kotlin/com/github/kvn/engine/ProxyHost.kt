package com.github.kvn.engine

/**
 * The literal address the engine must be handed for the proxy, from a
 * hostname or a literal in the link — strict, where [resolveHost] is lenient.
 *
 * Every connect pipeline resolves the proxy before the tunnel is up, excludes
 * that literal from the tunnel, and hands the engine the same literal
 * ([withResolvedHost]). A name that does not resolve must therefore fail
 * here, with the platform's own reason (an `UnknownHostException` says why),
 * rather than travel on as a hostname the daemon refuses with a message
 * about its wire field, or that the engine resolves through the tunnel it
 * is bringing up. Cancellation propagates: a stop that lands during the
 * lookup must not be followed by a start.
 *
 * A literal is recognised by [isStrictIpLiteral], a real address in either
 * family — not by "contains a colon", which would wave `not:an:ip` through.
 * IPv4 is preferred among the answers; see [preferIpv4].
 *
 * iOS's [lookupHost] throws: not to be called there until it resolves.
 */
suspend fun resolveProxyHost(host: String): String {
    if (isStrictIpLiteral(host)) return host
    return preferIpv4(lookupHost(host)) ?: error("no address for $host")
}
