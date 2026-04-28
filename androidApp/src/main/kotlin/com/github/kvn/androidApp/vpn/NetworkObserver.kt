package com.github.kvn.androidApp.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Android adapter around [NetworkSelector]. Registers a `NetworkRequest` with
 * `NET_CAPABILITY_INTERNET + NET_CAPABILITY_NOT_VPN` so we observe the
 * underlying physical transport (Wi-Fi/cellular) instead of our own VPN.
 *
 * On a real handover, schedules a debounced [onRestartNeeded] call so the
 * caller can re-establish shoes against the new transport. The pure-logic
 * decision of "what counts as a real handover" lives in [NetworkSelector].
 */
class NetworkObserver(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onRestartNeeded: () -> Unit,
    private val log: Logger = Logger.withTag("KVN"),
) {
    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var restartJob: Job? = null
    private val selector = NetworkSelector<Network>(
        onAdoptInitial = { net -> log.i { "Initial underlying network: $net" } },
        onSwitch = { oldId, newId ->
            log.i { "Switching $oldId → $newId; scheduling restart" }
            scheduleRestart()
        },
        onLost = { log.i { "No fallback available; waiting for next onAvailable" } },
    )

    val activeNetwork: Network? get() = selector.activeNetwork

    fun start() {
        if (callback != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: run { log.w { "No ConnectivityManager" }; return }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                log.i { "Network available: $network" }
                selector.onAvailable(network)
            }
            override fun onLost(network: Network) {
                log.i { "Network lost: $network" }
                selector.onLost(network)
            }
            override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) {
                selector.onLinkChanged(network)
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, cb)
            callback = cb
            log.i { "Network callback registered" }
        }.onFailure { log.w(it) { "Failed to register network callback" } }
    }

    fun stop() {
        val cb = callback ?: return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { cm?.unregisterNetworkCallback(cb) }
            .onFailure { log.w(it) { "Failed to unregister network callback" } }
        callback = null
        restartJob?.cancel()
        restartJob = null
        selector.reset()
        log.i { "Network callback unregistered" }
    }

    private fun scheduleRestart() {
        restartJob?.cancel()
        restartJob = scope.launch {
            delay(NETWORK_DEBOUNCE_MS)
            onRestartNeeded()
        }
    }

    companion object {
        const val NETWORK_DEBOUNCE_MS = 500L
    }
}
