package com.github.kvn.androidApp.vpn

import android.content.Intent
import android.net.IpPrefix
import android.net.VpnService
import android.os.Build
import co.touchlab.kermit.Logger
import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.ResolverRefusal
import com.github.kvn.engine.TrafficRateTracker
import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.decodeDnsChoice
import com.github.kvn.notification.loadNotificationStrings
import com.github.kvn.session.TunnelPlan
import com.shoesproxy.ShoesNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.net.InetAddress

/**
 * Foreground VPN service that hosts the shoes engine.
 *
 * Lifecycle:
 *   onStartCommand(ACTION_START, EXTRA_SHARE_LINK=…)
 *     → startForeground(NOTIFICATION_ID, Connecting-notification, SPECIAL_USE)
 *     → notificationRefreshJob = collect VpnStateHolder.state, repost on change
 *     → connect(url): parse → resolve host → install TUN → shoes.start
 *   onStartCommand(ACTION_STOP) → teardown(), stopSelf()
 *   onDestroy / onRevoke → shoes.stop, close the TUN fd, cancel the session
 *                          coroutines, stopForeground (REMOVE or DETACH).
 *
 * State is published through [VpnStateHolder]. [VpnState.Error] is sticky:
 * once published, [onDestroy] does not overwrite it, and [stopForeground]
 * uses STOP_FOREGROUND_DETACH so the user sees the failure reason in the
 * notification shade after the service stops.
 */
class KVNVpnService : VpnService() {

    private val log = Logger.withTag("KVN")
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val shoesSession = ShoesSession()
    private val trafficRateTracker = TrafficRateTracker()

    private val foreground = ForegroundController(
        service = this,
        state = VpnStateHolder.state,
        serverTagProvider = { serverTag },
        ratesProvider = { currentRates },
        scope = scope,
    )
    @Volatile private var activeDns: DnsChoice = DnsChoice.Default
    @Volatile private var serverTag: String? = null
    @Volatile private var connectUrl: String? = null
    @Volatile private var currentRates: TrafficRates = TrafficRates(0L, 0L)

    /**
     * True while the active chain is a UDP tunnel (WireGuard / AmneziaWG),
     * whose endpoint socket shoes can rebind in place on a network change.
     * For those, a restart is strictly worse than the rebind: same recovery,
     * but it also tears down the TUN and every connection through it.
     */
    @Volatile private var chainRebindsInPlace: Boolean = false
    private val networkObserver = NetworkObserver(
        context = this,
        scope = scope,
        onRestartNeeded = {
            if (chainRebindsInPlace) {
                log.i { "Network handover; chain rebinds in place, not restarting" }
            } else {
                scope.launch { restart() }
            }
        },
        onNetworkChanged = {
            // Safe from any thread and when nothing is running; does no I/O
            // on the calling thread.
            runCatching { ShoesNative.networkChanged() }
                .onSuccess { rebound -> if (rebound > 0) log.i { "shoes rebound $rebound endpoint(s)" } }
                .onFailure { log.w(it) { "ShoesNative.networkChanged threw" } }
        },
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val url = intent.getStringExtra(EXTRA_SHARE_LINK)
                if (url.isNullOrBlank()) return stopWithError("Missing VLESS URL")
                activeDns =
                    decodeDnsChoice(
                        intent.getStringExtra(EXTRA_DNS_PROVIDER),
                        intent.getStringExtra(EXTRA_DNS_CUSTOM),
                    )
                foreground.enter()
                scope.launch {
                    // Load localized notification strings (suspend, CMP resources)
                    foreground.strings = loadNotificationStrings()
                    VpnNotification.ensureChannel(this@KVNVpnService, foreground.strings)
                    connect(url)
                }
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

    private suspend fun connect(url: String) {
        connectUrl = url
        runConnect(url)
        // Register only after the first successful Connected publish.
        // Skipped on Error paths because runConnect already called failWith → stopSelf.
        // Both belong here and not in runConnect: restart() re-enters runConnect
        // on every network handover without tearing down, and each pass would
        // otherwise stack another ticker onto the scope.
        if (VpnStateHolder.state.value is VpnState.Connected) {
            networkObserver.start()
            AndroidLogFiles.startRotation(scope, this)
        }
    }

    /**
     * Runs the full connect path: parse → resolve → install TUN → start shoes.
     * Used by both first-time connect and the restart-on-network-change
     * path. Idempotent in the sense that it can run on top of a previously-torn-
     * down session as long as `shoesSession.stop()` was called first.
     */
    private suspend fun runConnect(url: String) {
        log.i { "Connecting…" }

        val parsed = try {
            TunnelPlan.parse(url)
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            return failWith("Invalid share link: ${t.message}", t)
        }
        serverTag = parsed.tag
        // The chosen DNS, judged from the parsed link before any lookup: an
        // IPv6 resolver that the tunnel could not reach would be advertised
        // to every app and then dropped. The same rule desktop and iOS apply.
        TunnelPlan.refusedResolver(parsed, activeDns, platformCarriesIpv6 = true)?.let { refusal ->
            return failWith(refusal.message(), null, refusal)
        }

        // The shared plan resolves the proxy while normal networking is still
        // available — after the TUN is installed every lookup from this
        // process loops through it — and hands shoes that literal with the
        // hostname kept as TLS SNI. IPv6 is carried: TunInterface routes it
        // into the tunnel, and the plan drops it only for a peer that cannot
        // deliver it. Not yet observed on a device -- see
        // docs/known-issues-ipv6-leak.md.
        val plan = try {
            TunnelPlan.resolved(parsed, activeDns, platformCarriesIpv6 = true)
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            return failWith("Failed to resolve proxy host '${parsed.host}': ${t.message}", t)
        }
        val cfg = plan.config
        log.i { "Resolved ${plan.named}; ipv6: ${plan.ipv6Note(platformCarriesIpv6 = true)}" }

        chainRebindsInPlace = cfg is WireGuardConfig || cfg is AmneziaWgConfig

        val pfd = try {
            val builder = Builder().apply {
                // Both families, from one description -- see TunInterface for why
                // IPv6 is captured rather than left alone.
                TunInterface.addresses.forEach { addAddress(it.address, it.prefixLength) }
                TunInterface.routes.forEach { addRoute(it.address, it.prefixLength) }
                plan.dnsServers.forEach(::addDnsServer)
                setMtu(TunInterface.MTU)
                setBlocking(false)
            }

            // Exclude the proxy server's IP from the TUN routes so shoes' own
            // upstream socket bypasses the tunnel. Otherwise shoes' proxy
            // connection loops back into the TUN it just installed (shoes
            // does not currently call protect() on outbound sockets — see
            // shoes/src/tun/platform.rs TODO comment). Requires API 33+.
            //
            // cfg.host is the literal the plan resolved, so this is a parse,
            // not a lookup. The prefix length comes from the address's family:
            // a /32 on a v6 address excluded 2^96 addresses from the tunnel
            // (docs/known-issues-ipv6-leak.md, "What fix 1 broke").
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching {
                    val proxyAddr = InetAddress.getByName(cfg.host)
                    builder.excludeRoute(IpPrefix(proxyAddr, ProxyAddress.prefixLength(proxyAddr)))
                    log.i { "Excluded proxy IP ${cfg.host}/${ProxyAddress.prefixLength(proxyAddr)} from TUN routes" }
                }.onFailure { log.w(it) { "excludeRoute failed; tunnel may loop" } }
            } else {
                log.w { "API < 33; cannot excludeRoute — tunnel will likely loop" }
            }

            builder.establish()
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            return failWith("Failed to build TUN: ${t.message}", t)
        } ?: return failWith("Builder.establish() returned null", null)

        shoesSession.start(
            pfd = pfd,
            yamlFor = { tunFd -> plan.yaml(tunFd) },
            protect = { fd -> protect(fd) },
            onTrafficUpdate = { upload, download ->
                val current = VpnStateHolder.state.value
                if (current is VpnState.Connected) {
                    VpnStateHolder.update(VpnState.Connected(upload, download))
                    currentRates = trafficRateTracker.update(upload, download)
                    foreground.refreshNotification()
                }
            },
        ).fold(
            onSuccess = { handle ->
                // Tell Android which physical network we're routing over. Without
                // this, downstream apps' NetworkCapabilities still report the VPN
                // itself as the underlying network, breaking metered behavior.
                networkObserver.activeNetwork?.let { setUnderlyingNetworks(arrayOf(it)) }
                VpnStateHolder.update(VpnState.Connected())
                log.i { "Connected (handle=$handle, server=${cfg.host}:${cfg.port})" }
            },
            onFailure = { e ->
                currentCoroutineContext().ensureActive()
                return failWith(e.message ?: "shoes start failed", e)
            },
        )
    }

    /**
     * Publishes [VpnState.Error] and tears the service down. Caller does not
     * need to do extra cleanup — [teardown] handles it.
     */
    private fun failWith(
        reason: String,
        cause: Throwable?,
        refusal: ResolverRefusal? = null,
    ) {
        log.e(cause) { "VPN error: $reason" }
        VpnStateHolder.update(VpnState.Error(reason, cause, refusal))
        teardown()      // VpnService.onDestroy isn't reliable; release TUN here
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

        shoesSession.stop()
        networkObserver.stop()

        // Cancel the session's coroutines, not the scope itself. A cancelled
        // scope never accepts work again, and this service instance outlives a
        // stop: Android does not destroy a VpnService while its TUN is up, so
        // the next ACTION_START used to launch connect() into a dead scope and
        // sit in Connecting forever. Both collaborators cancel and clear their
        // own jobs, so this only has to catch the connect coroutine.
        scope.coroutineContext.cancelChildren()

        foreground.exit(keepNotification = isError)

        // The URL contains the user's UUID and any REALITY keys — drop the
        // reference once the session is over so it doesn't survive in memory
        // until the process dies.
        connectUrl = null

        // Drop the previous-tick samples and zero the cached rates so a fresh
        // connect doesn't carry stale numbers into the first notification frame.
        trafficRateTracker.reset()
        currentRates = TrafficRates(0L, 0L)

        if (!isError && VpnStateHolder.state.value !is VpnState.Disconnected) {
            VpnStateHolder.update(VpnState.Disconnected)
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
        shoesSession.stop()
        runConnect(url)
    }

    companion object {
        const val ACTION_START      = "com.github.kvn.action.START"
        const val ACTION_STOP       = "com.github.kvn.action.STOP"
        const val EXTRA_SHARE_LINK   = "com.github.kvn.extra.VLESS_URL"
        const val EXTRA_DNS_PROVIDER = "com.github.kvn.extra.DNS_PROVIDER"
        const val EXTRA_DNS_CUSTOM = "com.github.kvn.extra.DNS_CUSTOM"
    }
}
