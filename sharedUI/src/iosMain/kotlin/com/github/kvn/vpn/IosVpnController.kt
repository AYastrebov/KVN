package com.github.kvn.vpn

import co.touchlab.kermit.Logger
import com.github.kvn.engine.ShoesConfigGenerator
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.parseVlessUrl
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

private val log = Logger.withTag("KVN/iOS")

/**
 * Real iOS [VpnController] — generates the shoes YAML config from a VLESS URL,
 * writes it to the App Group container via [IosVpnBridge], then starts/stops the
 * Network Extension tunnel.
 *
 * The [IosVpnBridge] is implemented in Swift (VPNManagerBridge.swift) and injected
 * at construction time from the iOS app's entry point.
 */
class IosVpnController(private val bridge: IosVpnBridge) : VpnController {

    private val _state = MutableStateFlow<VpnState>(VpnState.Disconnected)
    override val state: StateFlow<VpnState> = _state.asStateFlow()

    // iOS has no runtime permissions equivalent to Android's POST_NOTIFICATIONS
    // — never emits.
    override val warnings: SharedFlow<VpnWarning> =
        MutableSharedFlow<VpnWarning>().asSharedFlow()

    init {
        // Map NEVPNStatus (Int) to VpnState whenever the system reports a change
        bridge.onStatusChanged { statusRawValue ->
            val mapped = mapStatus(statusRawValue)
            log.d { "NEVPNStatus=$statusRawValue → $mapped" }
            _state.value = mapped
        }
        // Seed initial state
        _state.value = mapStatus(bridge.currentStatus())
    }

    override fun start(vlessUrl: String) {
        _state.value = VpnState.Connecting
        try {
            val config = parseVlessUrl(vlessUrl)
            // TUN fd placeholder — the Network Extension replaces $TUN_FD at startup
            val yaml = ShoesConfigGenerator.generate(config, tunFd = 0)
                .replace("device_fd: 0", "device_fd: \$TUN_FD")
            bridge.writeConfig(yaml)
            bridge.startTunnel()
            log.i { "Tunnel start requested for ${config.host}:${config.port}" }
        } catch (e: Exception) {
            log.e(e) { "Failed to start tunnel" }
            _state.value = VpnState.Error("Failed to start: ${e.message}")
        }
    }

    override fun stop() {
        _state.value = VpnState.Disconnecting
        bridge.stopTunnel()
        log.i { "Tunnel stop requested" }
    }

    private fun mapStatus(rawValue: Int): VpnState = when (rawValue) {
        0 -> VpnState.Disconnected     // NEVPNStatusInvalid
        1 -> VpnState.Disconnected     // NEVPNStatusDisconnected
        2 -> VpnState.Connecting       // NEVPNStatusConnecting
        3 -> VpnState.Connected()       // NEVPNStatusConnected
        4 -> VpnState.Connecting       // NEVPNStatusReasserting
        5 -> VpnState.Disconnecting    // NEVPNStatusDisconnecting
        else -> VpnState.Disconnected
    }
}
