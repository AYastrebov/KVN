package com.github.kvn.androidApp.vpn

import android.net.IpPrefix
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import co.touchlab.kermit.Logger
import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.session.CAPABILITY_IPV6
import com.github.kvn.session.EngineEvent
import com.github.kvn.session.TunnelEngine
import com.github.kvn.session.TunnelPlan
import com.shoesproxy.ShoesNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress

/** Traffic ticks arrive once a second from the engine's thread; a short buffer absorbs a slow collector. */
private const val EVENT_BUFFER = 16

/**
 * The Android engine behind the shared `TunnelController`: shoes in-process
 * over JNI, reading the TUN this [VpnService] establishes.
 *
 * What the controller does not do, this does:
 *
 *  - Builds the TUN from [TunInterface] (both families) and the plan's
 *    resolvers, excludes the proxy's literal from its routes on API 33+ so
 *    shoes' own upstream socket bypasses the tunnel it just installed, and
 *    hands the descriptor to [ShoesSession], which owns it from then on.
 *  - Tells Android which physical network the tunnel rides on, so apps
 *    behind it see metered state and the like.
 *  - Watches that network. shoes rebinds a UDP tunnel's endpoint socket in
 *    place on every change; for everything else a real handover is reported
 *    as [EngineEvent.NetworkChanged], and the controller rebuilds the
 *    session — a stop and a start on the same plan, ordered with every
 *    other request under its lock. The engine never restarts a session on
 *    its own, so every event it emits is about the session the controller
 *    last started.
 *
 * The controller serialises [start] and [stop] and never starts over a live
 * session (it stops first), so there is no lock here; [shutdown] is the one
 * caller outside that order, and the little it has to agree on with a
 * start in flight is under [registration]. `resolvesProxy` is true: the
 * controller resolves the proxy while normal networking is still available
 * — after the TUN is up every lookup from this process loops through it —
 * and the literal is what this excludes from the routes.
 */
class AndroidTunnelEngine(
    private val service: VpnService,
    private val scope: CoroutineScope,
    private val shoesSession: ShoesSession = ShoesSession(),
    private val log: Logger = Logger.withTag("KVN"),
) : TunnelEngine {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = EVENT_BUFFER)
    override val events: Flow<EngineEvent> = _events.asSharedFlow()

    override val resolvesProxy: Boolean = true

    /** The plan of the live session; null between sessions. Under [registration]. */
    private var plan: TunnelPlan? = null

    /**
     * Set by [shutdown]: the service is being destroyed, and nothing may be
     * brought up after it. Decided together with a session's registration
     * (the plan and the network callback) under [registration], since
     * [shutdown] is synchronous and cannot wait for a start in flight:
     * either the start registers and shutdown then unregisters, or shutdown
     * comes first and the start finds it and brings its session down.
     */
    private var shutDown = false
    private val registration = Any()

    /**
     * True while the active chain is a UDP tunnel (WireGuard / AmneziaWG),
     * whose endpoint socket shoes rebinds in place on a network change. For
     * those a rebuild is strictly worse than the rebind: same recovery, but
     * it also tears down the TUN and every connection through it.
     */
    @Volatile private var chainRebindsInPlace = false

    /** The server's display tag for the notification; null between sessions. */
    val serverTag: String? get() = synchronized(registration) { plan?.config?.tag }

    private val networkObserver =
        NetworkObserver(
            context = service,
            scope = scope,
            onRestartNeeded = {
                val session = synchronized(registration) { plan }
                if (chainRebindsInPlace) {
                    log.i { "Network handover; chain rebinds in place, not restarting" }
                } else if (session != null) {
                    log.i { "Network handover; asking the controller to rebuild the session" }
                    // A suspending emit: the buffer is shared with the traffic
                    // ticks, and a handover must not be dropped for a full one.
                    // Still about the same session when it goes out: a stop
                    // and a replacement in the meantime make it moot, and the
                    // replacement may be a chain that rebinds in place.
                    scope.launch {
                        if (synchronized(registration) { plan } === session) _events.emit(EngineEvent.NetworkChanged)
                    }
                }
            },
            // Tell Android which physical network we're routing over. Without
            // this, downstream apps' NetworkCapabilities still report the VPN
            // itself as the underlying network, breaking metered behavior.
            // From the observer, which knows it first and on every switch —
            // the observer is started after the session is registered, so
            // this never runs without one.
            onActiveNetwork = { network ->
                if (synchronized(registration) { plan } != null) service.setUnderlyingNetworks(arrayOf(network))
            },
            onNetworkChanged = {
                // Safe from any thread and when nothing is running; does no I/O
                // on the calling thread.
                runCatching { ShoesNative.networkChanged() }
                    .onSuccess { rebound -> if (rebound > 0) log.i { "shoes rebound $rebound endpoint(s)" } }
                    .onFailure { log.w(it) { "ShoesNative.networkChanged threw" } }
            },
        )

    /** [TunInterface] routes both families into the tunnel, so IPv6 is carried, not dropped. */
    override suspend fun capabilities(): Set<String> = setOf(CAPABILITY_IPV6)

    override suspend fun start(plan: TunnelPlan) {
        synchronized(registration) {
            check(!shutDown) { "the service is shutting down" }
            check(this.plan == null) { "a session is already running; the controller stops it before starting another" }
        }
        bringUp(plan)
        // Decide and register under the monitor shutdown() takes on the main
        // thread; the teardown a lost race needs runs outside it — shoes'
        // stop blocks for seconds.
        val refused =
            synchronized(registration) {
                if (!shutDown) {
                    this.plan = plan
                    networkObserver.start()
                }
                shutDown
            }
        if (refused) {
            bringDown()
            error("the engine has been shut down")
        }
        _events.emit(EngineEvent.Running)
    }

    /**
     * Throws when shoes did not confirm the stop within its bound: the
     * descriptor is then leaked rather than closed (see [ShoesSession.stop])
     * and the tunnel may still be up, which the controller must report as
     * such rather than as Disconnected. Off the main thread, because that
     * wait is a blocking 5 s.
     */
    override suspend fun stop() {
        val released = withContext(Dispatchers.IO) { bringDown() }
        check(released) { "shoes did not release the TUN descriptor in time; the tunnel may still be up" }
    }

    /**
     * The synchronous safety net for `onDestroy`, where no coroutine can be
     * awaited: stops shoes and releases the descriptor without the
     * controller, which by then has nothing left to drive. Says what became
     * of the descriptor ([Shutdown]). Terminal: a start that reaches the
     * registration afterwards brings its session down and fails, a native
     * start already in flight — which nothing can interrupt — is stopped by
     * [ShoesSession] the moment it returns rather than having its descriptor
     * closed under it, and a descriptor established but not yet handed over
     * is refused and closed at the hand-over.
     */
    fun shutdown(): Shutdown {
        synchronized(registration) {
            shutDown = true
            networkObserver.stop()
            plan = null
        }
        // Terminal in the session wrapper too, under its lock: a start that
        // is between establishing its TUN and handing the descriptor over
        // has it refused and closed.
        val released = shoesSession.terminate()
        return when {
            shoesSession.leaked -> Shutdown.LEAKED
            released -> Shutdown.RELEASED
            else -> Shutdown.IN_FLIGHT
        }
    }

    /** What [shutdown] could say about the descriptor. */
    enum class Shutdown {
        /** Released, or there was none. */
        RELEASED,

        /**
         * A native start was still in flight; the wrapper releases its
         * descriptor the moment the call returns, and should that release
         * fail, the process-wide leak latch refuses the next start with the
         * reason — the UI learns it then, nothing being left to tell it now.
         */
        IN_FLIGHT,

        /** Known leaked: the tunnel may still be up. */
        LEAKED,
    }

    /** Builds the TUN and starts shoes on it; throws on either failure with nothing left open. */
    private suspend fun bringUp(plan: TunnelPlan) {
        chainRebindsInPlace = plan.config is WireGuardConfig || plan.config is AmneziaWgConfig
        val pfd = establishTun(plan)
        shoesSession
            .start(
                pfd = pfd,
                yamlFor = { tunFd -> plan.yaml(tunFd) },
                protect = { fd -> service.protect(fd) },
                onTrafficUpdate = { upload, download -> _events.tryEmit(EngineEvent.Traffic(upload, download)) },
            ).getOrThrow()
        log.i { "Connected (server=${plan.config.host}:${plan.config.port})" }
    }

    /**
     * The TUN as [TunInterface] describes it, with the plan's resolvers
     * advertised and the proxy's literal excluded. The exclusion needs
     * API 33; below it the tunnel will likely loop, which is logged, not
     * fatal, as it always was.
     */
    private fun establishTun(plan: TunnelPlan): ParcelFileDescriptor {
        val builder =
            service.Builder().apply {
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
        // connection loops back into the TUN it just installed (shoes does
        // not call protect() on outbound sockets — see shoes/src/tun/
        // platform.rs). plan.config.host is the literal the controller
        // resolved, so this is a parse, not a lookup. The prefix length comes
        // from the address's family: a /32 on a v6 address excluded 2^96
        // addresses from the tunnel (docs/known-issues-ipv6-leak.md, "What
        // fix 1 broke").
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val proxyAddr = InetAddress.getByName(plan.config.host)
                val prefixLength = ProxyAddress.prefixLength(proxyAddr)
                builder.excludeRoute(IpPrefix(proxyAddr, prefixLength))
                log.i { "Excluded proxy IP ${plan.config.host}/$prefixLength from TUN routes" }
            }.onFailure { log.w(it) { "excludeRoute failed; tunnel may loop" } }
        } else {
            log.w { "API < 33; cannot excludeRoute — tunnel will likely loop" }
        }
        return builder.establish() ?: error("Builder.establish() returned null")
    }

    /**
     * Idempotent: the observer, then shoes and the descriptor it reads, then
     * the plan. True when the TUN is confirmed released.
     */
    private fun bringDown(): Boolean {
        networkObserver.stop()
        val released = shoesSession.stop()
        synchronized(registration) { plan = null }
        return released
    }
}
