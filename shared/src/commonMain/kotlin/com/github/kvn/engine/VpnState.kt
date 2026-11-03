package com.github.kvn.engine

/**
 * Represents the current state of the VPN tunnel across all platforms.
 *
 * `Error` is sticky: once set, it stays until the next explicit Connect attempt.
 * The service's `onDestroy` teardown does not overwrite it, so the user actually
 * sees the failure reason.
 */
sealed class VpnState {
    data object Disconnected  : VpnState()
    data object Connecting    : VpnState()
    data class  Connected(
        val uploadBytes: Long = 0,
        val downloadBytes: Long = 0,
    ) : VpnState()
    data object Disconnecting : VpnState()

    /**
     * [reason] is English, for the log and for a surface with no string
     * bundle; a surface that has one formats [refusal], [startFailure] or
     * [outdatedHelper] in the user's language when one is set, and shows
     * [reason] otherwise.
     */
    data class Error(
        val reason: String,
        val cause: Throwable? = null,
        val refusal: ResolverRefusal? = null,
        val startFailure: StartFailure? = null,
        val outdatedHelper: OutdatedHelper? = null,
    ) : VpnState()
}
