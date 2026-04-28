package com.github.kvn.androidApp.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationManagerCompat
import co.touchlab.kermit.Logger
import com.github.kvn.engine.ShoesConfigGenerator
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.parseVlessUrl
import com.shoesproxy.ShoesNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress

/**
 * Foreground VPN service that hosts the shoes engine.
 *
 * Lifecycle:
 *   onStartCommand(ACTION_START, EXTRA_VLESS_URL=…)
 *     → startForeground(NOTIFICATION_ID, Connecting-notification, SPECIAL_USE)
 *     → notificationRefreshJob = collect VpnStateHolder.state, repost on change
 *     → connect(url): parse → resolve host → install TUN → detachFd → shoes.start
 *   onStartCommand(ACTION_STOP) → stopSelf()
 *   onDestroy / onRevoke → shoes.stop, cancel scope, release pfd,
 *                          cancel refresh job, stopForeground (REMOVE or DETACH).
 *
 * State is published through [VpnStateHolder]. [VpnState.Error] is sticky:
 * once published, [onDestroy] does not overwrite it, and [stopForeground]
 * uses STOP_FOREGROUND_DETACH so the user sees the failure reason in the
 * notification shade after the service stops.
 */
class KVNVpnService : VpnService() {

    private val log = Logger.withTag("KVN")
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var shoesHandle: Long = 0L
    private var tunPfd: ParcelFileDescriptor? = null
    private var notificationRefreshJob: Job? = null
    private var serverTag: String? = null
    private var connectUrl: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var currentNetwork: Network? = null
    private val availableNetworks = mutableSetOf<Network>()
    private val linkPropsSeen = mutableSetOf<Network>()
    private var initialNetworkSeeded = false
    private var restartJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val url = intent.getStringExtra(EXTRA_VLESS_URL)
                if (url.isNullOrBlank()) return stopWithError("Missing VLESS URL")
                enterForegroundOnce()
                startNotificationRefresh()
                scope.launch { connect(url) }
                return START_STICKY
            }
            ACTION_STOP -> {
                log.i { "ACTION_STOP received" }
                // VpnService holds an implicit system binding while the TUN is
                // established. stopSelf() alone won't reach onDestroy() until
                // the TUN is released — which only happens when we stop shoes.
                // Run the full teardown inline so the system can actually let
                // the service die. teardown() is idempotent: onDestroy may
                // still fire later and re-run it as a no-op.
                teardown()
                stopSelf()
            }
            else -> log.w { "Unknown action: ${intent?.action}" }
        }
        return START_NOT_STICKY
    }

    private fun enterForegroundOnce() {
        val notification = VpnNotification.build(this, VpnStateHolder.state.value, serverTag)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                VpnNotification.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            @Suppress("DEPRECATION")
            startForeground(VpnNotification.NOTIFICATION_ID, notification)
        }
    }

    private fun startNotificationRefresh() {
        if (notificationRefreshJob != null) return
        notificationRefreshJob = scope.launch {
            VpnStateHolder.state.collect { state ->
                runCatching {
                    NotificationManagerCompat.from(this@KVNVpnService).notify(
                        VpnNotification.NOTIFICATION_ID,
                        VpnNotification.build(this@KVNVpnService, state, serverTag),
                    )
                }.onFailure { log.w(it) { "Notification update failed" } }
            }
        }
    }

    private suspend fun connect(url: String) {
        connectUrl = url
        runConnect(url)
        // Register only after the first successful Connected publish.
        // Skipped on Error paths because runConnect already called failWith → stopSelf.
        if (VpnStateHolder.state.value is VpnState.Connected) {
            registerNetworkCallback()
        }
    }

    /**
     * Runs the full connect path: parse → resolve → install TUN → start shoes.
     * Used by both first-time connect and the (future) restart-on-network-change
     * path. Idempotent in the sense that it can run on top of a previously-torn-
     * down session as long as `stopShoesAndCloseTun()` was called first.
     */
    private suspend fun runConnect(url: String) {
        log.i { "Connecting…" }

        val parsed = try {
            parseVlessUrl(url)
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            return failWith("Invalid VLESS URL: ${t.message}", t)
        }
        serverTag = parsed.tag

        // Pre-resolve the proxy hostname while normal networking is still
        // available. After we install the TUN, all DNS queries from this
        // process loop through the TUN itself — shoes can't resolve its
        // own upstream host. Keep the original hostname as TLS SNI so the
        // server-cert validation still works.
        val cfg = try {
            withContext(Dispatchers.IO) { resolveHost(parsed) }
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            return failWith("Failed to resolve proxy host '${parsed.host}': ${t.message}", t)
        }

        val pfd = try {
            val builder = Builder()
                .addAddress("10.0.0.2", 24)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .setMtu(9000)
                .setBlocking(false)

            // Exclude the proxy server's IP from the TUN routes so shoes' own
            // upstream socket bypasses the tunnel. Otherwise shoes' proxy
            // connection loops back into the TUN it just installed (shoes
            // does not currently call protect() on outbound sockets — see
            // shoes/src/tun/platform.rs TODO comment). Requires API 33+.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching {
                    val proxyAddr = InetAddress.getByName(cfg.host)
                    builder.excludeRoute(IpPrefix(proxyAddr, 32))
                    log.i { "Excluded proxy IP ${cfg.host} from TUN routes" }
                }.onFailure { log.w(it) { "excludeRoute failed; tunnel may loop" } }
            } else {
                log.w { "API < 33; cannot excludeRoute — tunnel will likely loop" }
            }

            builder.establish()
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            return failWith("Failed to build TUN: ${t.message}", t)
        } ?: return failWith("Builder.establish() returned null", null)

        tunPfd = pfd
        val tunFd = pfd.detachFd() // ownership → Rust per shoes' API contract

        val yaml = ShoesConfigGenerator.generate(cfg, tunFd)

        val handle = try {
            ShoesNative.start(yaml) { fd -> protect(fd) }
        } catch (t: Throwable) {
            tunPfd?.close()
            tunPfd = null
            currentCoroutineContext().ensureActive()
            return failWith("shoes start threw: ${t.message}", t)
        }

        if (handle <= 0L) {
            // shoes returns -1 on failure (per ShoesNative.kt KDoc).
            tunPfd?.close()
            tunPfd = null
            return failWith("shoes failed to start (handle = $handle)", null)
        }

        shoesHandle = handle

        // Tell Android which physical network we're routing over. Without this,
        // downstream apps' NetworkCapabilities still report the VPN itself as
        // the underlying network, breaking metered/cost-aware behavior.
        currentNetwork?.let { setUnderlyingNetworks(arrayOf(it)) }

        // shoes parses the YAML and starts the engine on a background task,
        // *after* start() returns. A bad config makes shoes log to logcat with
        // tag "shoes" and never enter the running state. Probe isRunning() once
        // after a short delay to surface that failure as an Error.
        delay(500)
        if (!ShoesNative.isRunning()) {
            return failWith("shoes engine failed to initialize (check logcat tag=shoes)", null)
        }

        VpnStateHolder.update(VpnState.Connected)
        log.i { "Connected (handle=$handle, server=${cfg.host}:${cfg.port})" }
    }

    /**
     * Idempotent: stops shoes (releasing the TUN fd) and closes the pfd.
     * Safe to call multiple times. After this returns, [shoesHandle] is 0
     * and [tunPfd] is null.
     */
    private fun stopShoesAndCloseTun() {
        if (shoesHandle != 0L) {
            runCatching { ShoesNative.stop(shoesHandle) }
                .onFailure { log.e(it) { "ShoesNative.stop threw" } }
            shoesHandle = 0L
        }
        runCatching { tunPfd?.close() }
            .onFailure { log.e(it) { "tunPfd.close threw" } }
        tunPfd = null
    }

    /**
     * Publishes [VpnState.Error] and tears the service down. Caller does not
     * need to do extra cleanup — [onDestroy] handles it.
     */
    private fun failWith(reason: String, cause: Throwable?) {
        log.e(cause) { "VPN error: $reason" }
        VpnStateHolder.update(VpnState.Error(reason, cause))
        stopSelf()
    }

    private fun stopWithError(reason: String): Int {
        failWith(reason, null)
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        log.w { "VPN revoked by system" }
        stopSelf() // teardown happens in onDestroy
        super.onRevoke()
    }

    override fun onDestroy() {
        log.i { "onDestroy — tearing down" }
        teardown()
        super.onDestroy()
    }

    /**
     * Idempotent teardown. Stops shoes (which releases the TUN fd, letting the
     * system release its VpnService binding), closes the pfd, cancels coroutine
     * jobs, demotes from foreground (REMOVE on normal stop, DETACH on Error so
     * the failure reason stays visible), and updates [VpnStateHolder].
     *
     * Called from both [onDestroy] and the ACTION_STOP path because Android
     * doesn't reliably invoke onDestroy on a VpnService until its TUN is
     * released — so we must do the release ourselves before stopSelf().
     */
    private fun teardown() {
        val isError = VpnStateHolder.state.value is VpnState.Error
        if (!isError && VpnStateHolder.state.value !is VpnState.Disconnecting &&
            VpnStateHolder.state.value !is VpnState.Disconnected
        ) {
            VpnStateHolder.update(VpnState.Disconnecting)
        }

        stopShoesAndCloseTun()

        unregisterNetworkCallback()
        restartJob?.cancel()
        restartJob = null

        notificationRefreshJob?.cancel()
        notificationRefreshJob = null
        if (scope.coroutineContext[Job]?.isActive == true) scope.cancel()

        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(if (isError) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(!isError)
        }

        if (!isError && VpnStateHolder.state.value !is VpnState.Disconnected) {
            VpnStateHolder.update(VpnState.Disconnected)
        }
    }

    /**
     * Pre-resolves [VlessConfig.host] to an IP literal. Must be called before
     * the TUN is installed — once the TUN is up, all DNS queries from this
     * process loop through it.
     *
     * If the host is already an IP literal, [InetAddress.getByName] returns it
     * unchanged. For TLS-secured profiles without an explicit SNI, the
     * original hostname becomes the SNI so cert validation still works.
     */
    private fun resolveHost(parsed: VlessConfig): VlessConfig {
        val originalHost = parsed.host
        val resolved = InetAddress.getByName(originalHost).hostAddress ?: originalHost
        log.i { "Resolved $originalHost → $resolved" }
        val sni = parsed.sni ?: when (parsed.security) {
            is VlessConfig.Security.Tls -> originalHost
            else -> null
        }
        return parsed.copy(host = resolved, sni = sni)
    }

    /**
     * Registers a default-network callback. Idempotent: subsequent calls
     * after the first are no-ops while the existing callback is still
     * registered. Call [unregisterNetworkCallback] before re-registering
     * if you ever need to recreate it.
     */
    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: run { log.w { "No ConnectivityManager; skipping network callback" }; return }

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onNetworkAvailable(network)
            override fun onLost(network: Network) = onNetworkLost(network)
            override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) {
                onNetworkLinkChanged(network)
            }
        }
        // We're a VPN service. registerDefaultNetworkCallback would return our
        // own VPN as the default and miss underlying-transport changes. Instead
        // request a non-VPN, internet-capable network so we observe the
        // physical transport (Wi-Fi or cellular) under us.
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        initialNetworkSeeded = false
        runCatching {
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
            log.i { "Network callback registered" }
        }.onFailure { log.w(it) { "Failed to register network callback" } }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { cm?.unregisterNetworkCallback(cb) }
            .onFailure { log.w(it) { "Failed to unregister network callback" } }
        networkCallback = null
        availableNetworks.clear()
        linkPropsSeen.clear()
        currentNetwork = null
        initialNetworkSeeded = false
        log.i { "Network callback unregistered" }
    }

    /**
     * `registerNetworkCallback(request, cb)` reports ALL networks matching
     * the request, not just the active one. So at registration time on a
     * device with both Wi-Fi and cellular up, we get two near-simultaneous
     * `onAvailable` callbacks. We must distinguish "the network we're using
     * was lost" from "an additional network is available too" — only the
     * first warrants a restart.
     *
     * Tracking model:
     *  - [availableNetworks] is the set of all networks currently up.
     *  - [currentNetwork] is the one we're actually routing over (set on the
     *    first onAvailable; carried until lost).
     *  - We restart only when [currentNetwork] is lost AND a fallback exists
     *    (or when it's lost and a fallback later appears).
     */
    private fun onNetworkAvailable(network: Network) {
        availableNetworks += network
        log.i { "Network available: $network (set=$availableNetworks)" }

        if (currentNetwork != null) return // already routing over something; new arrival is just a backup

        currentNetwork = network
        if (!initialNetworkSeeded) {
            initialNetworkSeeded = true
            log.i { "Initial underlying network: $network" }
            return // no restart on the very first network we ever observe
        }

        // We had no current network and one just appeared — restart so shoes
        // binds to the new transport.
        log.i { "Recovering with $network; scheduling restart" }
        scheduleRestart()
    }

    private fun onNetworkLost(network: Network) {
        availableNetworks -= network
        linkPropsSeen -= network
        log.i { "Network lost: $network (set=$availableNetworks)" }

        if (network != currentNetwork) return // we weren't using it; no action needed

        // Our active transport is gone. Cancel any pending restart, then pick
        // a fallback if one is already available; otherwise wait for the next
        // onAvailable.
        restartJob?.cancel()
        restartJob = null

        val fallback = availableNetworks.firstOrNull()
        currentNetwork = fallback
        if (fallback != null) {
            log.i { "Failover to $fallback; scheduling restart" }
            scheduleRestart()
        } else {
            log.i { "No fallback available; waiting for next onAvailable" }
        }
    }

    private fun onNetworkLinkChanged(network: Network) {
        if (network != currentNetwork) return // we don't care about other networks' link changes

        // The system fires onLinkPropertiesChanged once right after onAvailable
        // to deliver the initial link properties. Ignore that first event per
        // network — only react to genuine subsequent changes (e.g., DHCP
        // renewal). [linkPropsSeen.add] returns true the first time only.
        if (linkPropsSeen.add(network)) {
            log.i { "Initial link properties for $network; ignoring" }
            return
        }

        // Same network, but its IP/DNS may have changed (e.g., DHCP renewal).
        // Treat as a restart trigger — shoes' upstream socket is bound to the
        // old IP and won't survive.
        log.i { "Link properties changed for $network; scheduling restart" }
        scheduleRestart()
    }

    private fun scheduleRestart() {
        restartJob?.cancel()
        restartJob = scope.launch {
            delay(500) // debounce flap
            restart()
        }
    }

    /**
     * Tears down shoes (releasing the TUN fd) and re-runs [runConnect] with
     * the cached [connectUrl]. State briefly transitions through Connecting
     * and back to Connected. Sticky Error is honored: if state is already
     * Error, we don't auto-recover (user must Connect again).
     */
    private suspend fun restart() {
        if (VpnStateHolder.state.value is VpnState.Error) {
            log.i { "Skipping restart; state is sticky Error" }
            return
        }
        val url = connectUrl ?: run {
            log.w { "Restart requested but no connectUrl stored; skipping" }
            return
        }
        log.i { "Restarting after network change" }
        VpnStateHolder.update(VpnState.Connecting)
        stopShoesAndCloseTun()
        runConnect(url)
    }

    companion object {
        const val ACTION_START    = "com.github.kvn.action.START"
        const val ACTION_STOP     = "com.github.kvn.action.STOP"
        const val EXTRA_VLESS_URL = "com.github.kvn.extra.VLESS_URL"
    }
}
