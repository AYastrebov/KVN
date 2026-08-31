package com.github.kvn.vpn

import co.touchlab.kermit.Logger
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.Hysteria2Config
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.ShoesConfigGenerator
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.isIpLiteral
import com.github.kvn.engine.parseShareLink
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

    override fun start(shareLink: String, dns: DnsProvider) {
        _state.value = VpnState.Connecting
        try {
            val config = parseShareLink(shareLink)
            requirePortHoppingHasLiteralIp(config)
            // `device_fd: 0` is a stand-in: the Network Extension passes the real
            // descriptor to `shoes_start_with_fd`, which overrides it.
            val yaml = ShoesConfigGenerator.generate(config, tunFd = 0, dns = dns)
            // The IPs the extension advertises as the tunnel's resolvers —
            // the same values Android hands to addDnsServer. shoes answers
            // them from the DoH provider when one is configured.
            val dnsServers =
                listOf(dns.ip, dns.secondaryIp)
                    .filter { it.isNotBlank() }
                    .joinToString(",")
            bridge.writeConfig(yaml, dnsServers)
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

/**
 * Fails a Hysteria2 port-hopping config whose address is still a hostname.
 *
 * shoes refuses that combination at config load — the peer address is fixed
 * for the connection's life, so a hostname has nowhere to re-resolve to. Android
 * never hits it because KVNVpnService resolves before generating the config;
 * iOS passes the share link's host through unchanged, so the refusal would
 * reach the user as a tunnel that failed to start with the reason buried in the
 * extension's error file.
 *
 * Raising it here names the cause at the point the user pressed Connect. The
 * real fix is to resolve on this path too, the way Android does.
 */
private fun requirePortHoppingHasLiteralIp(config: ServerConfig) {
    val hopping = (config as? Hysteria2Config)?.portHopping ?: return
    require(isIpLiteral(config.host)) {
        "Port hopping ($hopping) needs a literal IP, but this server is configured as " +
            "\"${config.host}\". iOS does not resolve it first — use the server's IP address."
    }
}
