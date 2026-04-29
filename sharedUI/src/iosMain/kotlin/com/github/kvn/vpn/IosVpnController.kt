package com.github.kvn.vpn

import co.touchlab.kermit.Logger
import com.github.kvn.engine.DnsProvider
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
 * Sentinel value embedded in the YAML config. The Network Extension replaces
 * it with the real TUN file descriptor at startup.
 */
private const val TUN_FD_PLACEHOLDER = "__TUN_FD__"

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

    override fun start(vlessUrl: String, dns: DnsProvider) {
        _state.value = VpnState.Connecting
        try {
            val config = parseVlessUrl(vlessUrl)
            // Use a dedicated sentinel for the TUN fd — the NE replaces it at startup
            val yaml = ShoesConfigGenerator.generate(config, tunFd = 0, dns = dns)
                .replace("device_fd: 0", "device_fd: $TUN_FD_PLACEHOLDER")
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

    /**
     * Maps NEVPNStatus.rawValue to [VpnState].
     * When transitioning to Disconnected, checks [IosVpnBridge.lastError]
     * to surface tunnel errors from the Network Extension.
     */
    private fun mapStatus(rawValue: Int): VpnState = when (rawValue) {
        0 -> checkForError() ?: VpnState.Disconnected     // NEVPNStatusInvalid
        1 -> checkForError() ?: VpnState.Disconnected     // NEVPNStatusDisconnected
        2 -> VpnState.Connecting                           // NEVPNStatusConnecting
        3 -> VpnState.Connected()                          // NEVPNStatusConnected
        4 -> VpnState.Connecting                           // NEVPNStatusReasserting
        5 -> VpnState.Disconnecting                        // NEVPNStatusDisconnecting
        else -> VpnState.Disconnected
    }

    /**
     * If the NE wrote an error to the App Group, return [VpnState.Error].
     * Only promotes to Error if we were previously connecting/connected
     * (not if the user explicitly stopped).
     */
    private fun checkForError(): VpnState.Error? {
        val current = _state.value
        if (current is VpnState.Disconnecting || current is VpnState.Disconnected) {
            return null // User-initiated stop, don't check for errors
        }
        val error = bridge.lastError() ?: return null
        log.e { "Tunnel error from NE: $error" }
        return VpnState.Error(error)
    }
}
