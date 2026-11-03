package com.github.kvn.androidApp.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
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

    /**
     * What the callback listens for. The builder adds its defaults too —
     * `TRUSTED`, `NOT_RESTRICTED`, and from Android 12 `NOT_VCN_MANAGED` —
     * which [snapshot] must match, or a network the callback never announces
     * would look lost when the window closes.
     */
    private val request: NetworkRequest by lazy {
        NetworkRequest
            .Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
    }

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

                override fun onCapabilitiesChanged(
                    network: Network,
                    caps: NetworkCapabilities,
                ) {
                    rebindGate.onValidation(network, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                }

                override fun onLinkPropertiesChanged(
                    network: Network,
                    props: LinkProperties,
                ) {
                    rebindGate.onLinkChanged(network, props)
                    selector.onLinkChanged(network)
                }
            }
        // Not prepared: a snapshot before registering at least keeps the
        // replay from being judged against itself.
        if (!prepared) rebindGate.reset(snapshot(cm))
        prepared = false
        // No replay will come of a failed registration, nor any callback,
        // so no window to time.
        if (register(cm, cb)) {
            val window = rebindGate.window()
            settleJob =
                scope.launch {
                    delay(REPLAY_SETTLE_MS)
                    rebindGate.settle(window)
                }
        }
    }

    private fun register(
        cm: ConnectivityManager,
        cb: ConnectivityManager.NetworkCallback,
    ): Boolean =
        runCatching {
            cm.registerNetworkCallback(request, cb)
            callback = cb
            log.i { "Network callback registered" }
        }.onFailure { log.w(it) { "Failed to register network callback" } }
            .isSuccess

    fun stop() {
        // The timers first, whether or not a callback was registered: left
        // running, they would act on the next session.
        restartJob?.cancel()
        restartJob = null
        settleJob?.cancel()
        settleJob = null
        prepared = false
        val cb = callback ?: return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { cm?.unregisterNetworkCallback(cb) }
            .onFailure { log.w(it) { "Failed to unregister network callback" } }
        callback = null
        selector.reset()
        log.i { "Network callback unregistered" }
    }

    /**
     * The networks a callback would be told about, with their link
     * properties and validation, read synchronously: what the registration replay will
     * repeat, so filtered by the callback's own [request]. `allNetworks` is
     * deprecated for listening, which the callback does; for a one-off
     * snapshot it is the only synchronous source.
     */
    @Suppress("DEPRECATION")
    private fun snapshot(cm: ConnectivityManager): Map<Network, Seen<LinkProperties>> =
        runCatching {
            cm.allNetworks
                .mapNotNull { network ->
                    cm
                        .getNetworkCapabilities(network)
                        ?.takeIf(::matchesRequest)
                        ?.let { caps ->
                            network to
                                Seen(
                                    props = cm.getLinkProperties(network),
                                    validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                                )
                        }
                }.toMap()
        }.getOrElse {
            log.w(it) { "Could not read the networks before registering; the replay will rebind once" }
            emptyMap()
        }

    /**
     * Whether the callback would be told about a network with [caps]. Before
     * Android 11 there is no `canBeSatisfiedBy`, so the request's
     * capabilities are spelled out: the two it adds and the builder's
     * defaults of that era (`NOT_VCN_MANAGED` came with Android 12).
     */
    private fun matchesRequest(caps: NetworkCapabilities): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            request.canBeSatisfiedBy(caps)
        } else {
            listOf(
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_NOT_VPN,
                NetworkCapabilities.NET_CAPABILITY_TRUSTED,
                NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED,
            ).all(caps::hasCapability)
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
