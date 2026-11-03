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
 *   rather than errored. The one exception is the replay Android delivers on
 *   registration: callbacks that only repeat the networks there just before
 *   it are held back by [RebindGate] for [REPLAY_SETTLE_MS], since they
 *   rebound every new WireGuard-family session right after its first
 *   handshake and cost it 5 s. A real change in that window is owed,
 *   including one since [prepare] snapshotted the networks before the
 *   endpoint came up.
 * - [onRestartNeeded] fires debounced, and only on what [NetworkSelector]
 *   judges to be a real handover. Restarting tears down the TUN and every
 *   connection through it, so it is the fallback, not the first move.
 */
class NetworkObserver(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onRestartNeeded: () -> Unit,
    private val onNetworkChanged: () -> Unit = {},
    private val log: Logger = Logger.withTag("KVN"),
) {
    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile private var restartJob: Job? = null

    @Volatile private var settleJob: Job? = null

    /** Whether [prepare] took this session's snapshot, so [start] need not. */
    @Volatile private var prepared = false

    private val rebindGate = RebindGate<Network, LinkProperties>(rebind = onNetworkChanged)

    private val selector =
        NetworkSelector<Network>(
            onAdoptInitial = { net -> log.i { "First network seen: $net" } },
            onSwitch = { oldId, newId ->
                log.i { "Switching $oldId → $newId; scheduling restart" }
                scheduleRestart()
            },
            onLost = { log.i { "No fallback available; waiting for next onAvailable" } },
        )

    /**
     * Before the session's endpoint comes up: snapshot the networks there,
     * against which [start]'s registration replay is judged. Taken this
     * early, a network lost while the endpoint comes up, with no callback
     * yet to report it, shows as one the replay no longer announces.
     */
    fun prepare() {
        if (callback != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        rebindGate.reset(snapshot(cm))
        prepared = true
    }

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
                    rebindGate.onAvailable(network)
                    selector.onAvailable(network)
                }

                override fun onLost(network: Network) {
                    log.i { "Network lost: $network" }
                    rebindGate.onLost(network)
                    selector.onLost(network)
                }

                override fun onLinkPropertiesChanged(
                    network: Network,
                    props: LinkProperties,
                ) {
                    rebindGate.onLinkChanged(network, props)
                    selector.onLinkChanged(network)
                }
            }
        val request =
            NetworkRequest
                .Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
        // Not prepared: a snapshot before registering at least keeps the
        // replay from being judged against itself.
        if (!prepared) rebindGate.reset(snapshot(cm))
        prepared = false
        runCatching {
            cm.registerNetworkCallback(request, cb)
            callback = cb
            log.i { "Network callback registered" }
        }.onFailure { log.w(it) { "Failed to register network callback" } }
        settleJob =
            scope.launch {
                delay(REPLAY_SETTLE_MS)
                rebindGate.settle()
            }
    }

    fun stop() {
        val cb = callback ?: return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { cm?.unregisterNetworkCallback(cb) }
            .onFailure { log.w(it) { "Failed to unregister network callback" } }
        callback = null
        restartJob?.cancel()
        restartJob = null
        settleJob?.cancel()
        settleJob = null
        selector.reset()
        log.i { "Network callback unregistered" }
    }

    /**
     * The networks a callback would be told about, with their link
     * properties, read synchronously: what the registration replay will
     * repeat. `allNetworks` is deprecated for listening, which the callback
     * does; for a one-off snapshot it is the only synchronous source.
     */
    @Suppress("DEPRECATION")
    private fun snapshot(cm: ConnectivityManager): Map<Network, LinkProperties?> =
        runCatching {
            cm.allNetworks
                .filter { network ->
                    cm.getNetworkCapabilities(network)?.let {
                        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    } == true
                }.associateWith { cm.getLinkProperties(it) }
        }.getOrElse {
            log.w(it) { "Could not read the networks before registering; the replay will rebind once" }
            emptyMap()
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

        /**
         * How long the registration replay is held back from shoes. Android
         * delivers it within milliseconds; a second leaves room on a slow
         * device and is far below the 5 s the replay used to cost.
         */
        const val REPLAY_SETTLE_MS = 1_000L
    }
}
