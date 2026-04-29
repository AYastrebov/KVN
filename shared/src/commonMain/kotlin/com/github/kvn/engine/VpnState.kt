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
    data class  Error(val reason: String, val cause: Throwable? = null) : VpnState()
}
