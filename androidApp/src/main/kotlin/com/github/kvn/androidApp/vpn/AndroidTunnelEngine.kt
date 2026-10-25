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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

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
 *    place on every change; for everything else a real handover tears the
 *    session down and brings it up again on the same plan — an engine-level
 *    restart the controller never sees unless it fails, when it becomes
 *    [EngineEvent.Died] and the sticky Error the user has to act on.
 *
 * The controller serialises [start] and [stop]; the restart runs on its own,
 * so the three share [lifecycle]. `resolvesProxy` is true: the controller
 * resolves the proxy while normal networking is still available — after the
 * TUN is up every lookup from this process loops through it — and the
 * literal is what this excludes from the routes.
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

    private val lifecycle = Mutex()

    /**
     * Requests — the controller's start and stop — waiting for [lifecycle].
     * A restart that wins the lock with one waiting does not run: the
     * request will take the session down or replace it anyway, and a
     * teardown and a blocking native start in between would only hold it
     * up for seconds. (Whose death a failed restart is, the controller
     * decides by the plan the `Died` names — this count is not for that.)
     */
    private val pendingRequests = AtomicInteger(0)

    /** The plan of the live session — what a network-change restart re-runs; null between sessions. */
    @Volatile private var plan: TunnelPlan? = null

    /**
     * Set by [shutdown]: the service is being destroyed, and nothing may be
     * brought up after it. Decided together with a session's registration
     * (the plan and the network callback) under [registration], since
     * [shutdown] cannot take the suspending [lifecycle] lock: either the
     * start registers and shutdown then unregisters, or shutdown comes first
     * and the start finds it and brings its session down.
     */
    private var shutDown = false
    private val registration = Any()

    /**
     * True while the active chain is a UDP tunnel (WireGuard / AmneziaWG),
     * whose endpoint socket shoes rebinds in place on a network change. For
     * those a restart is strictly worse than the rebind: same recovery, but
     * it also tears down the TUN and every connection through it.
     */
    @Volatile private var chainRebindsInPlace = false

    /** The server's display tag for the notification; null between sessions. */
    val serverTag: String? get() = plan?.config?.tag

    private val networkObserver =
        NetworkObserver(
            context = service,
            scope = scope,
            onRestartNeeded = {
                // Decided again under the lock in restart(): by the time the
                // coroutine gets there the session may be another.
                val requested = plan
                if (chainRebindsInPlace) {
                    log.i { "Network handover; chain rebinds in place, not restarting" }
                } else if (requested != null) {
                    scope.launch { restart(requested) }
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

    /** [TunInterface] routes both families into the tunnel, so IPv6 is carried, not dropped. */
    override suspend fun capabilities(): Set<String> = setOf(CAPABILITY_IPV6)

    override suspend fun start(plan: TunnelPlan) =
        request {
            check(!shutDown) { "the service is shutting down" }
            if (this.plan != null) {
                // A start over a live session — only reachable through the
                // controller's ordering edge cases, never from the UI, which
                // offers a stop instead. The old session comes down first,
                // and must be confirmed down: a second session over a
                // descriptor shoes may still be reading is not a start.
                log.i { "start over a live session; stopping it first" }
                check(withContext(Dispatchers.IO) { bringDown() }) {
                    "the previous session did not release its TUN descriptor in time; the tunnel may still be up"
                }
            }
            bringUp(plan)
            // Decide and register under the monitor shutdown() takes on the
            // main thread; the teardown a lost race needs runs outside it —
            // shoes' stop blocks for seconds.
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
            _events.emit(EngineEvent.Running(of = plan))
        }

    /**
     * Throws when shoes did not confirm the stop within its bound: the
     * descriptor is then leaked rather than closed (see [ShoesSession.stop])
     * and the tunnel may still be up, which the controller must report as
     * such rather than as Disconnected. Off the main thread, because that
     * wait is a blocking 5 s and the controller's `settleEngine()` is called
     * from the service's main-thread mirror.
     */
    override suspend fun stop() =
        request {
            val released = withContext(Dispatchers.IO) { bringDown() }
            check(released) { "shoes did not release the TUN descriptor in time; the tunnel may still be up" }
        }

    /**
     * A controller request: counted as pending from before it waits for the
     * lock until it holds it — the count is read by a restart under the
     * lock, so it must drop before this request releases the lock, or a
     * restart acquiring it next would skip for a request that has already
     * run. A request cancelled while waiting is uncounted in the `finally`.
     */
    private suspend fun request(block: suspend () -> Unit) {
        pendingRequests.incrementAndGet()
        var waiting = true
        try {
            lifecycle.withLock {
                waiting = false
                pendingRequests.decrementAndGet()
                block()
            }
        } finally {
            if (waiting) pendingRequests.decrementAndGet()
        }
    }

    /**
     * The synchronous safety net for `onDestroy`, where no coroutine can be
     * awaited: stops shoes and releases the descriptor without the lock or
     * the controller, which by then has nothing left to drive. Says what
     * became of the descriptor ([Shutdown]). Terminal: a
     * start or restart that reaches the lock afterwards brings nothing up,
     * a native start already in flight — which nothing can interrupt — is
     * stopped by [ShoesSession] the moment it returns rather than having its
     * descriptor closed under it, and a descriptor established but not yet
     * handed over is refused and closed at the hand-over.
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

    /**
     * A real network handover: the session comes down and up again on the
     * same plan — same resolved literal, same TUN description. Only the
     * session it was asked for ([requested]), and only if that chain still
     * wants a restart rather than the in-place rebind: both are decided
     * again under the lock, since a replacement session may have taken the
     * lock first, and not with a request already waiting (see
     * [pendingRequests]). A failure ends the session the way an engine death
     * does — the controller shows the sticky Error and the user connects
     * again — and the `Died` names the session, so a replacement the
     * controller has already handed over is never charged with it.
     */
    private suspend fun restart(requested: TunnelPlan) {
        lifecycle.withLock {
            val stale = synchronized(registration) { shutDown } || plan !== requested
            val superseded =
                when {
                    stale -> "the session is no longer the live one"
                    pendingRequests.get() > 0 -> "a request is waiting for the engine and will change the session"
                    else -> null
                }
            if (superseded != null) {
                log.i { "Restart skipped: $superseded" }
                return
            }
            if (chainRebindsInPlace) {
                log.i { "Network handover; chain rebinds in place, not restarting" }
                return
            }
            log.i { "Restarting after network change" }
            runCatching {
                check(shoesSession.stop()) { "shoes did not release the TUN descriptor in time" }
                bringUp(requested)
            }.onFailure { failure ->
                currentCoroutineContext().ensureActive()
                log.e(failure) { "Reconnect after a network change failed" }
                bringDown()
                // Named after the session it is about, so a replacement
                // handed over before the controller consumes it is not
                // charged with it.
                _events.emit(
                    EngineEvent.Died("Reconnect after a network change failed: ${failure.message}", of = requested),
                )
            }
        }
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
        // Tell Android which physical network we're routing over. Without
        // this, downstream apps' NetworkCapabilities still report the VPN
        // itself as the underlying network, breaking metered behavior.
        networkObserver.activeNetwork?.let { service.setUnderlyingNetworks(arrayOf(it)) }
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
        plan = null
        return released
    }
}
