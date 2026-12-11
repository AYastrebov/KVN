package com.github.kvn.engine

/**
 * Why a start was refused before it reached the engine: the desktop helper
 * runs a shoes older than [minimum], which does not read the config this KVN
 * writes (see `ShoesDaemonEngine`). Structured rather than a sentence, like
 * [ResolverRefusal]: every surface that shows it words it from its own
 * string bundle. [message] is the English form for logs and for a surface
 * without one.
 */
data class OutdatedHelper(
    /** The shoes version the installed helper reports. */
    val engineVersion: String,
    /** The first shoes version that reads this KVN's config. */
    val minimum: String,
) {
    fun message(): String =
        "The VPN helper runs shoes $engineVersion, which is too old for this version of KVN. Update the " +
            "helper to shoes $minimum or later: restart KVN and accept its offer to update the helper, or " +
            "reinstall KVN."
}

/** An engine's way to hand [OutdatedHelper] to the controller, which publishes it on the error. */
class OutdatedHelperException(
    val outdated: OutdatedHelper,
) : Exception(outdated.message())
