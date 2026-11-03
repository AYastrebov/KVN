package com.github.kvn.vpn

import co.touchlab.kermit.Logger
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.VpnState
import com.github.kvn.session.TunnelPlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val log = Logger.withTag("KVN/iOS")

/** How often we poll the App Group's traffic-stats.json while Connected. */
private const val TRAFFIC_POLL_INTERVAL_MS = 1_000L

/**
 * Real iOS [VpnController] — generates the shoes YAML config from a VLESS URL,
 * writes it to the App Group container via [IosVpnBridge], then starts/stops the
 * Network Extension tunnel.
 *
 * The [IosVpnBridge] is implemented in Swift (VPNManagerBridge.swift) and injected
 * at construction time from the iOS app's entry point.
 *
 * While the tunnel is Connected, this controller polls
 * [IosVpnBridge.currentTrafficStats] once per second and updates the StateFlow's
 * `Connected(uploadBytes, downloadBytes)` so the shared UI can render live
 * throughput. Polling is paused on every other state — the loop launches lazily
 * on entry into Connected and is cancelled on exit.
 */
class IosVpnController(
    private val bridge: IosVpnBridge,
) : VpnController {
    private val _state = MutableStateFlow<VpnState>(VpnState.Disconnected)
    override val state: StateFlow<VpnState> = _state.asStateFlow()

    // iOS has no runtime permissions equivalent to Android's POST_NOTIFICATIONS
    // — never emits.
    override val warnings: SharedFlow<VpnWarning> =
        MutableSharedFlow<VpnWarning>().asSharedFlow()

    // Default dispatcher (not Main) because the poll loop calls into Swift's
    // synchronous JSON file reader — we don't want the UI thread doing 1Hz file
    // I/O. MutableStateFlow.value is thread-safe; Compose re-dispatches the
    // collection back to Main.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pollJob: Job? = null

    init {
        bridge.onStatusChanged { statusRawValue ->
            val mapped = mapStatus(statusRawValue)
            log.d { "NEVPNStatus=$statusRawValue → $mapped" }
            _state.value = mapped
            updateTrafficPolling(mapped)
        }
        val initial = mapStatus(bridge.currentStatus())
        _state.value = initial
        updateTrafficPolling(initial)
    }

    override fun start(
        shareLink: String,
        dns: DnsChoice,
    ) {
        _state.value = VpnState.Connecting
        try {
            // The shared plan, unresolved: the extension resolves the proxy
            // for itself, and `makeNetworkSettings` carries no IPv6, so the
            // dropping shape it is. `device_fd: 0` is a stand-in — the
            // extension passes the real descriptor to `shoes_start_with_fd`.
            // The resolver IPs are what the extension advertises as the
            // tunnel's resolvers, the same values Android hands to
            // addDnsServer; shoes answers them from the DoH provider when
            // one is configured.
            val parsed = TunnelPlan.parse(shareLink)
            TunnelPlan.refusedResolver(parsed, dns, platformCarriesIpv6 = false)?.let { refusal ->
                _state.value = VpnState.Error(refusal.message(), refusal = refusal)
                return
            }
            val plan = TunnelPlan.of(parsed, dns, platformCarriesIpv6 = false)
            bridge.writeConfig(plan.yaml(), plan.dnsServers.joinToString(","))
            bridge.startTunnel()
            log.i {
                "Tunnel start requested for ${plan.config.host}:${plan.config.port}" +
                    plan.homeNetworkNote?.let { ", $it" }.orEmpty()
            }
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
    private fun mapStatus(rawValue: Int): VpnState =
        when (rawValue) {
            0 -> checkForError() ?: VpnState.Disconnected
            1 -> checkForError() ?: VpnState.Disconnected
            2 -> VpnState.Connecting
            3 -> VpnState.Connected()
            4 -> VpnState.Connecting
            5 -> VpnState.Disconnecting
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
            return null
        }
        val error = bridge.lastError() ?: return null
        log.e { "Tunnel error from NE: $error" }
        return VpnState.Error(error)
    }

    /**
     * Start the 1Hz traffic-stats poll loop on entry into [VpnState.Connected],
     * cancel it on exit. Idempotent — repeated calls with a Connected state
     * don't spawn additional jobs.
     */
    private fun updateTrafficPolling(state: VpnState) {
        if (state is VpnState.Connected) {
            if (pollJob?.isActive != true) {
                pollJob =
                    scope.launch {
                        while (isActive) {
                            delay(TRAFFIC_POLL_INTERVAL_MS)
                            bridge.currentTrafficStats()?.let { snap ->
                                val cur = _state.value
                                if (cur is VpnState.Connected) {
                                    _state.value =
                                        VpnState.Connected(
                                            uploadBytes = snap.uploadBytes,
                                            downloadBytes = snap.downloadBytes,
                                        )
                                }
                            }
                        }
                    }
            }
        } else {
            pollJob?.cancel()
            pollJob = null
        }
    }
}
