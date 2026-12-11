package com.github.kvn.desktopApp

import co.touchlab.kermit.Logger
import com.github.kvn.desktopApp.daemon.DaemonChannel
import com.github.kvn.desktopApp.daemon.DaemonClient
import com.github.kvn.desktopApp.daemon.DaemonPaths
import com.github.kvn.desktopApp.daemon.ShoesDaemonEngine
import com.github.kvn.desktopApp.daemon.hasDaemon
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.SimulatedEngine
import com.github.kvn.desktopApp.vpn.UnavailableEngine
import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.StartFailureException
import com.github.kvn.session.TunnelEngine
import io.grpc.ManagedChannel
import kotlinx.coroutines.CoroutineScope

private val log = Logger.withTag("KVN/Desktop/Engine")

/** Set to `true` to work on the UI without a daemon; see [SimulatedEngine]. */
private const val SIMULATE_VARIABLE = "KVN_SIMULATED_ENGINE"

internal fun simulationRequested(env: (String) -> String? = System::getenv): Boolean = env(SIMULATE_VARIABLE) == "true"

/**
 * The one place that decides the app's *behaviour* by operating system. The
 * install flow's `shouldOfferInstall` and `Elevation.forOs` also read the OS
 * name — sanctioned by the design's install-flow carve-out — but they choose
 * how to raise a password prompt, not what the app does.
 *
 * Every OS [hasDaemon] names gets the real engine when a daemon is listening.
 * Otherwise it is an [UnavailableEngine]: the app opens, and Connect says why
 * there is no VPN. Windows reaches the same daemon protocol over the same kind
 * of socket: an AF_UNIX socket, which `DaemonChannel` opens through the JDK
 * where Netty has no native transport. An OS without a daemon never opens the
 * socket, since one at that path there would belong to something else.
 *
 * The simulation is never a fallback, only what [simulate] asks for: it reports
 * Connected and tunnels nothing, which a user cannot tell from a VPN.
 *
 * Nothing below this line asks what OS it is on. When the engine needs to know
 * whether routes and DNS are managed, it reads `capabilities` from `Hello`,
 * which the daemon reports rather than the client inferring.
 */
internal fun selectEngine(
    osName: String,
    socketExists: Boolean,
    scope: CoroutineScope,
    paths: DesktopPaths,
    simulate: Boolean = false,
    openChannel: () -> ManagedChannel = { DaemonChannel.open(DaemonPaths.socket) },
): TunnelEngine =
    when {
        simulate -> {
            log.w { "$SIMULATE_VARIABLE is set: connections are simulated and nothing is tunnelled" }
            SimulatedEngine(scope)
        }
        !hasDaemon(osName) -> UnavailableEngine { IllegalStateException("KVN has no system helper for $osName") }
        !socketExists -> UnavailableEngine { StartFailureException(StartFailure.NO_HELPER) }
        else -> daemonEngine(scope, paths, openChannel)
    }

/**
 * The engine over the daemon's socket. `DaemonChannel.open` throws when no
 * Unix-socket transport works on this host — no native one loaded and the JDK
 * cannot open AF_UNIX either, as on a Windows older than 1803. Uncaught, that
 * propagates out of `main()` and the app never opens a window: the user cannot
 * reach the logs, the settings, or anything else, because a *daemon* problem
 * killed the *app*. So the app opens, and Connect gives the reason.
 */
private fun daemonEngine(
    scope: CoroutineScope,
    paths: DesktopPaths,
    openChannel: () -> ManagedChannel,
): TunnelEngine =
    try {
        ShoesDaemonEngine(DaemonClient(openChannel()), scope, paths)
    } catch (
        @Suppress("TooGenericExceptionCaught") e: Exception,
    ) {
        log.w(e) { "Could not open the daemon socket; connecting will fail" }
        UnavailableEngine { IllegalStateException("KVN cannot reach its system helper: ${e.message}", e) }
    }
