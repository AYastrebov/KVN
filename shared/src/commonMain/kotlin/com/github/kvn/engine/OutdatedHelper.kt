package com.github.kvn.engine

/**
 * Why a start was refused before it reached the engine: the desktop helper
 * runs a shoes older than [minimum], which cannot serve this session safely
 * (one that drops IPv6 on a helper routing IPv6 in; see
 * `ShoesDaemonEngine`). Structured rather than a sentence, like
 * [ResolverRefusal]: every surface that shows it words it from its own
 * string bundle. [message] is the English form for logs and for a surface
 * without one.
 */
data class OutdatedHelper(
    /** The shoes version the installed helper reports. */
    val engineVersion: String,
    /** The first shoes version that serves the session. */
    val minimum: String,
) {
    fun message(): String =
        "The VPN helper runs shoes $engineVersion, which routes IPv6 into the tunnel but cannot refuse it " +
            "cleanly for this server, so every site with an IPv6 address would fail to load. Update the " +
            "helper to shoes $minimum or later: restart KVN and accept its offer to update the helper, or " +
            "reinstall KVN."
}

/** An engine's way to hand [OutdatedHelper] to the controller, which publishes it on the error. */
class OutdatedHelperException(
    val outdated: OutdatedHelper,
) : Exception(outdated.message())
