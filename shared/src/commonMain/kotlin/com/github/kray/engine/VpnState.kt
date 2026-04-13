package com.github.kray.engine

/**
 * Represents the current state of the VPN tunnel across all platforms.
 */
enum class VpnState {
    Disconnected,
    Connecting,
    Connected,
    Disconnecting,
    Error,
}
