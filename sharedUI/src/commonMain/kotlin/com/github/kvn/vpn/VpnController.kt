package com.github.kvn.vpn

import com.github.kvn.engine.VpnState
import kotlinx.coroutines.flow.StateFlow

/**
 * Platform-specific VPN tunnel controller.
 *
 * Android wires this through to `KVNVpnService` over `startService` intents,
 * observing `VpnStateHolder` (the same state the service writes to). iOS / Desktop
 * stays simulated until the engine integration lands.
 *
 * The Compose-scoped prepare-consent / notification-permission launchers are
 * the responsibility of the platform's controller-construction site, not of
 * this interface — see `rememberAndroidVpnController` on Android.
 */
interface VpnController {
    val state: StateFlow<VpnState>

    /** Start (or re-start) the tunnel using the given VLESS URL. */
    fun start(vlessUrl: String)

    /** Tear the tunnel down. Idempotent. */
    fun stop()
}
