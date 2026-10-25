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
 * Two things come out of it, at different costs:
 *
 * - [onNetworkChanged] fires on every callback the system delivers, undebounced.
 *   shoes asks for exactly that (`ShoesNative.networkChanged` KDoc) — it is
 *   cheap, safe from any thread, and rebinds a UDP tunnel's endpoint socket in
 *   place, which is the only way to recover a tunnel that has gone silent
 *   rather than errored.
 * - [onRestartNeeded] fires debounced, and only on what [NetworkSelector]
 *   judges to be a real handover. Restarting tears down the TUN and every
 *   connection through it, so it is the fallback, not the first move.
 */
class NetworkObserver(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onRestartNeeded: () -> Unit,
    private val onNetworkChanged: () -> Unit = {},
    /** The underlying network the tunnel should be declared to ride on: the first adopted, and each one switched to. */
    private val onActiveNetwork: (Network) -> Unit = {},
    private val log: Logger = Logger.withTag("KVN"),
) {
    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile private var restartJob: Job? = null

    private val selector =
        NetworkSelector<Network>(
            onAdoptInitial = { net ->
                log.i { "Initial underlying network: $net" }
                onActiveNetwork(net)
            },
            onSwitch = { oldId, newId ->
                log.i { "Switching $oldId → $newId; scheduling restart" }
                onActiveNetwork(newId)
                scheduleRestart()
            },
            onLost = { log.i { "No fallback available; waiting for next onAvailable" } },
        )

    val activeNetwork: Network? get() = selector.activeNetwork

    fun start() {
        if (callback != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            log.w { "No ConnectivityManager" }
            return
        }
        val cb =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    log.i { "Network available: $network" }
                    onNetworkChanged()
                    selector.onAvailable(network)
                }

                override fun onLost(network: Network) {
                    log.i { "Network lost: $network" }
                    onNetworkChanged()
                    selector.onLost(network)
                }

                override fun onLinkPropertiesChanged(
                    network: Network,
                    props: LinkProperties,
                ) {
                    onNetworkChanged()
                    selector.onLinkChanged(network)
                }
            }
        val request =
            NetworkRequest
                .Builder()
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
        restartJob =
            scope.launch {
                delay(NETWORK_DEBOUNCE_MS)
                onRestartNeeded()
            }
    }

    companion object {
        const val NETWORK_DEBOUNCE_MS = 500L
    }
}
