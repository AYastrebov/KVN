package com.github.kvn.vpn

/**
 * ObjC-compatible protocol that Swift's VPNManager implements.
 *
 * This is the Kotlin/Native ↔ Swift bridge. The Swift side conforms to
 * this protocol (exported as an ObjC protocol via SharedUI.framework),
 * and the Kotlin [IosVpnController] calls it.
 *
 * The protocol is intentionally minimal — just the operations the
 * Compose layer needs. All NEVPNManager details stay in Swift.
 */
interface IosVpnBridge {
    /** Write the shoes YAML config to the App Group shared container. */
    fun writeConfig(yaml: String)

    /** Start the VPN tunnel (loads preferences, saves, starts). */
    fun startTunnel()

    /** Stop the VPN tunnel. */
    fun stopTunnel()

    /**
     * Current tunnel status as an integer:
     * 0 = disconnected, 1 = connecting, 2 = connected,
     * 3 = disconnecting, 4 = reasserting, 5 = invalid
     *
     * Maps to NEVPNStatus.rawValue.
     */
    fun currentStatus(): Int

    /**
     * Register a callback that fires when the VPN status changes.
     * The callback receives the new status as an Int (same mapping as [currentStatus]).
     */
    fun onStatusChanged(callback: (Int) -> Unit)
}
