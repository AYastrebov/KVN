package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.VpnState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide hot state for the VPN tunnel.
 *
 * Written by [KVNVpnService], which mirrors the shared `TunnelController`'s
 * state into it while a session runs (and by the activity for
 * permission-denied / pre-start transitions). Read by any UI that wants to
 * observe the tunnel state.
 *
 * Same-process design: Android's `VpnService` runs in the main process, so a
 * singleton works without IPC. iOS goes through `NEVPNManager` instead.
 */
object VpnStateHolder {
    private val _state = MutableStateFlow<VpnState>(VpnState.Disconnected)
    val state: StateFlow<VpnState> = _state.asStateFlow()

    /** Only the service and the activity should call this. */
    fun update(next: VpnState) {
        _state.value = next
    }
}
