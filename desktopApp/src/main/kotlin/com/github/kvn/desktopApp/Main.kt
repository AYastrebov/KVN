package com.github.kvn.desktopApp

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import co.touchlab.kermit.Logger
import com.github.kvn.App
import com.github.kvn.desktopApp.daemon.BundledDaemon
import com.github.kvn.desktopApp.daemon.DaemonChannel
import com.github.kvn.desktopApp.daemon.DaemonClient
import com.github.kvn.desktopApp.daemon.DaemonInstaller
import com.github.kvn.desktopApp.daemon.DaemonPaths
import com.github.kvn.desktopApp.daemon.DaemonUpdateOffer
import com.github.kvn.desktopApp.daemon.RunningDaemon
import com.github.kvn.desktopApp.daemon.ShoesDaemonEngine
import com.github.kvn.desktopApp.daemon.UpdateDialogs
import com.github.kvn.desktopApp.daemon.askToInstall
import com.github.kvn.desktopApp.daemon.askToUpdate
import com.github.kvn.desktopApp.daemon.hasDaemon
import com.github.kvn.desktopApp.daemon.loadHelperUpdateStrings
import com.github.kvn.desktopApp.daemon.probeRunningDaemon
import com.github.kvn.desktopApp.daemon.reportHelperProblem
import com.github.kvn.desktopApp.daemon.reportInstallFailure
import com.github.kvn.desktopApp.daemon.shouldLookForUpdate
import com.github.kvn.desktopApp.daemon.shouldOfferInstall
import com.github.kvn.desktopApp.diagnostics.DesktopDiagnosticsLog
import com.github.kvn.desktopApp.storage.DesktopKSafe
import com.github.kvn.desktopApp.tray.HelpMenu
import com.github.kvn.desktopApp.tray.IndicatorAction
import com.github.kvn.desktopApp.tray.StatusIndicatorHost
import com.github.kvn.desktopApp.tray.macUninstallerFor
import com.github.kvn.desktopApp.tray.setUpIndicator
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.EngineLog
import com.github.kvn.desktopApp.vpn.SimulatedEngine
import com.github.kvn.engine.LogFileStore
import com.github.kvn.session.TunnelController
import com.github.kvn.session.TunnelEngine
import eu.anifantakis.lib.ksafe.KSafe
import io.grpc.ManagedChannel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.awt.Dimension
import java.awt.Frame
import java.nio.file.Files
import javax.imageio.ImageIO

private const val WINDOW_WIDTH_DP = 800
private const val WINDOW_HEIGHT_DP = 600
private const val MIN_WIDTH_PX = 350
private const val MIN_HEIGHT_PX = 600
private const val APP_ICON_RESOURCE = "/app-icon.png"

/**
 * How long to give a freshly installed daemon to bind its socket.
 *
 * `shoesd install` ends with `systemctl enable --now`, which returns as soon
 * as the unit is *started* — for a `Type=exec`/`simple` unit that is when the
 * process has been forked, not when it has bound anything. Checking the
 * socket in the microsecond after the installer returns therefore reads false
 * on a perfectly good install.
 *
 * Ten seconds is a ceiling on the bad case, not an expectation: the socket
 * normally appears within one or two polls, and this loop returns the moment
 * it does.
 */
private const val DAEMON_START_TIMEOUT_MS = 10_000L
private const val DAEMON_POLL_INTERVAL_MS = 100L
private const val NANOS_PER_MILLI = 1_000_000L

/**
 * How long an updated daemon gets to answer with its new version: launchd or
 * the service manager restarting it, plus shoes 0.8.3's own bootstrap retry,
 * which alone can take eight seconds.
 */
private const val DAEMON_UPDATE_TIMEOUT_MS = 20_000L

/** Each poll opens a channel and asks; twice a second is plenty. */
private const val DAEMON_UPDATE_POLL_MS = 500L
private val log = Logger.withTag("KVN/Desktop/Main")

/**
 * Loads the app icon bundled at [APP_ICON_RESOURCE] as a [Painter] for the
 * window's title bar / taskbar entry. Missing artwork, an unreadable stream
 * and a corrupt/truncated image all fall back to null (the platform's
 * default icon) rather than crashing the app at startup — `ImageIO.read` on
 * malformed PNG data can throw unchecked exceptions from the JDK's PNG
 * reader, not just [java.io.IOException], so the whole load is wrapped in
 * [runCatching] rather than a narrower catch clause.
 */
private fun loadAppIcon(): Painter? =
    runCatching {
        val stream = object {}.javaClass.getResourceAsStream(APP_ICON_RESOURCE)
        stream?.use { ImageIO.read(it)?.toComposeImageBitmap()?.let(::BitmapPainter) }
    }.onFailure {
        log.w(it) { "Could not load app icon from $APP_ICON_RESOURCE" }
    }.getOrNull()

/**
 * The process-lifetime [CoroutineScope] the app's dependencies run on.
 *
 * [dispatcher] is a default parameter, not a literal at the call site, so it
 * stays injectable — this is the composition root, so [main] is where it is
 * decided.
 */
private fun appScope(dispatcher: CoroutineDispatcher = Dispatchers.Default): CoroutineScope =
    CoroutineScope(SupervisorJob() + dispatcher)

/**
 * The one place that decides the app's *behaviour* by operating system. The
 * install flow's `shouldOfferInstall` and `Elevation.forOs` also read the OS
 * name — sanctioned by the design's install-flow carve-out — but they choose
 * how to raise a password prompt, not what the app does.
 *
 * Every OS [hasDaemon] names gets the real engine when a daemon is listening,
 * and falls back to the simulation when one is not — falling back rather than
 * failing is what lets the app open and offer to install one. Windows reaches
 * the same daemon protocol over the same kind of socket: an AF_UNIX socket,
 * which `DaemonChannel` opens through the JDK where Netty has no native
 * transport. Anything else stays simulated, since a socket at that path there
 * would belong to something else.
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
    openChannel: () -> ManagedChannel = { DaemonChannel.open(DaemonPaths.socket) },
): TunnelEngine {
    if (!hasDaemon(osName) || !socketExists) {
        return SimulatedEngine(scope)
    }
    // `DaemonChannel.open` throws when no Unix-socket transport works on this
    // host — no native one loaded and the JDK cannot open AF_UNIX either, as
    // on a Windows older than 1803. Uncaught, that
    // propagates out of `main()` and the app never opens a window: the user
    // cannot reach the logs, the settings, or anything else, because a
    // *daemon* problem killed the *app*. Falling back keeps the promise the
    // KDoc above makes.
    //
    // Not silent: the fallback is the simulated engine, which reports a
    // connection and carries nothing, so the reason has to reach the log
    // rather than only this branch.
    return try {
        ShoesDaemonEngine(DaemonClient(openChannel()), scope, paths)
    } catch (
        @Suppress("TooGenericExceptionCaught") e: Exception,
    ) {
        log.w(e) { "Could not open the daemon socket; falling back to the simulated engine" }
        SimulatedEngine(scope)
    }
}

/**
 * Waits for the daemon's socket to appear, up to [timeoutMs].
 *
 * Blocking and thread-sleeping on purpose: this runs from `main()` before
 * there is a window, a Compose scope or anything else to suspend on, in the
 * same "block until we know which engine to build" stretch as the install
 * itself.
 *
 * Every collaborator is a parameter so the wait is testable without a
 * privileged daemon or a real ten seconds.
 */
internal fun awaitDaemonSocket(
    timeoutMs: Long = DAEMON_START_TIMEOUT_MS,
    intervalMs: Long = DAEMON_POLL_INTERVAL_MS,
    elapsedMs: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
    sleep: (Long) -> Unit = { Thread.sleep(it) },
    socketExists: () -> Boolean = { Files.exists(DaemonPaths.socket) },
): Boolean = awaitUntil(timeoutMs, intervalMs, elapsedMs, sleep, socketExists)

/** [ready] polled every [intervalMs] until it holds or [timeoutMs] runs out. */
internal fun awaitUntil(
    timeoutMs: Long,
    intervalMs: Long,
    elapsedMs: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
    sleep: (Long) -> Unit = { Thread.sleep(it) },
    ready: () -> Boolean,
): Boolean {
    val deadline = elapsedMs() + timeoutMs
    while (true) {
        if (ready()) return true
        if (elapsedMs() >= deadline) return false
        sleep(intervalMs)
    }
}

/**
 * Asks the daemon on the socket what it is, on a channel of its own that is
 * closed again before returning: the engine opens its own afterwards, and an
 * update restarts the daemon underneath any channel opened before it.
 */
private fun probeDaemon(): RunningDaemon? =
    runCatching {
        // Owned: this runs once at startup and every half second while an
        // updated daemon restarts, and each channel's event loop group has to
        // go with it.
        DaemonChannel.openOwned(DaemonPaths.socket).use { owned ->
            runBlocking { probeRunningDaemon(DaemonClient(owned.channel)) }
        }
    }.onFailure { log.w(it) { "Could not open the daemon socket to ask its version" } }
        .getOrNull()

/** Install first, then update: an update is only offered over a daemon that is there. */
private fun offerDaemonSetup(osName: String) {
    offerDaemonInstall(osName)
    offerDaemonUpdate(osName)
}

/**
 * Offers to update an older installed daemon to the bundled one, and blocks on
 * it, for the reason [offerDaemonInstall] blocks: the engine is chosen from
 * what is listening afterwards. Only where a daemon is listening and this is a
 * packaged build with one to offer — a development run has none.
 */
private fun offerDaemonUpdate(osName: String) {
    val look =
        shouldLookForUpdate(
            osName = osName,
            socketExists = Files.exists(DaemonPaths.socket),
            bundledBinaryPresent = DaemonPaths.bundledBinary() != null,
            localBuild = BundledDaemon.LOCAL_BUILD,
        )
    if (!look) {
        if (BundledDaemon.LOCAL_BUILD) log.i { "this build bundles a local shoesd; not offering a daemon update" }
        return
    }
    val strings = runBlocking { loadHelperUpdateStrings() }
    val outcome =
        DaemonUpdateOffer(
            bundledVersion = BundledDaemon.VERSION,
            probe = ::probeDaemon,
            install = { runBlocking { DaemonInstaller().install() } },
            awaitVersion = { expected ->
                awaitUntil(DAEMON_UPDATE_TIMEOUT_MS, DAEMON_UPDATE_POLL_MS) { probeDaemon()?.version == expected }
            },
            dialogs =
                object : UpdateDialogs {
                    override fun ask(running: RunningDaemon) = askToUpdate(strings, running, BundledDaemon.VERSION)

                    override fun report(message: String) = reportHelperProblem(strings.title, message)
                },
            strings = strings,
        ).run()
    log.i { "daemon update offer: $outcome" }
}

/**
 * What to say when the installer succeeded but nothing came up listening.
 *
 * Distinct from an install *failure*: the files are in place and the unit is
 * enabled, so "try installing again" is the wrong advice and the service
 * manager's own status is the right place to look. Each platform's command is
 * named, because the user reading this is on exactly one of them and the
 * dialog has no other way to say which — except macOS, where shoes does not
 * document the launchd label and a guessed `launchctl` line would send the
 * user after a job that does not exist.
 */
private const val DAEMON_DID_NOT_START =
    "The helper was installed, but it did not start listening.\n\n" +
        "KVN will run without it for now — the VPN switch will not carry any traffic. " +
        "Check why the shoesd service did not come up — `systemctl status shoesd` on Linux, " +
        "`sc.exe query shoesd` on Windows, the system log on macOS — then restart KVN."

/**
 * Offers the daemon install at startup where it applies, and blocks on it.
 *
 * Blocking on purpose: the engine choice depends on whether the socket exists
 * afterwards, and there is no window yet to show progress in. A refusal or a
 * failure is not fatal — the app opens on the simulation and the user can
 * install later, which is why the failure is shown rather than thrown. The
 * message carries the manual command.
 */
private fun offerDaemonInstall(osName: String) {
    val offer =
        shouldOfferInstall(
            osName = osName,
            socketExists = Files.exists(DaemonPaths.socket),
            bundledBinaryPresent = DaemonPaths.bundledBinary() != null,
        )
    if (!offer || !askToInstall()) return
    runBlocking { DaemonInstaller().install() }
        .onFailure {
            log.w(it) { "Daemon install did not complete" }
            reportInstallFailure(it.message ?: "The helper could not be installed.")
        }.onSuccess {
            // A successful install is not yet a listening daemon — see
            // [awaitDaemonSocket]. Without this wait the check below runs
            // microseconds after `systemctl enable --now` returned, reads
            // false, and the whole session runs on the simulation having
            // told the user their install worked.
            if (!awaitDaemonSocket()) {
                log.w { "shoesd installed, but its socket never appeared" }
                reportInstallFailure(DAEMON_DID_NOT_START)
            }
        }
}

fun main() {
    val paths = DesktopPaths.forCurrentUser().ensureExists()
    // Before anything slow or visible: a second launch only asks the first
    // to come forward, and must not offer an install or touch the daemon.
    val instance = SingleInstance.acquire(paths.root.toString()) ?: return
    val store = LogFileStore(paths.logDir)
    // Process-lifetime scope: the app has no shutdown hook to run, and the JVM
    // process exiting (window close → exitApplication) tears this down with it.
    val scope = appScope()
    val osName = System.getProperty("os.name").orEmpty()
    offerDaemonSetup(osName)
    val engine =
        selectEngine(
            osName = osName,
            socketExists = Files.exists(DaemonPaths.socket),
            scope = scope,
            paths = paths,
        )
    val engineLog = EngineLog(store)
    val controller = TunnelController(engine, engineLog, scope)
    // KVN's own KSafe store, not KSafe's shared default; the first use moves
    // the servers an older build kept there — see DesktopKSafe.
    val configStore = DesktopKSafe.configStore(current = DesktopKSafe.open(paths), legacy = lazy { KSafe() })
    val diagnostics = DesktopDiagnosticsLog(store)
    val appIcon = loadAppIcon()

    val uninstaller = macUninstallerFor(osName)

    // The status indicator — see setUpIndicator for the choice it makes.
    val indicator =
        setUpIndicator(
            controller,
            controller.adopted,
            configStore,
            engineLog,
            scope,
            uninstaller = uninstaller,
        )
    instance.onActivation { indicator.controller.onAction(IndicatorAction.OPEN) }
    // uninstall.sh --user-data left the lock it could not unlink while held.
    indicator.controller.removeInstanceLock = instance::releaseAndRemoveDirectory

    application {
        indicator.controller.exit = ::exitApplication
        StatusIndicatorHost(indicator.kind, indicator.bus, indicator.trayState, indicator.controller)
        val windowVisible by indicator.controller.windowVisible.collectAsState()
        val openRequests by indicator.controller.openRequests.collectAsState()
        Window(
            title = "KVN",
            state = rememberWindowState(width = WINDOW_WIDTH_DP.dp, height = WINDOW_HEIGHT_DP.dp),
            visible = windowVisible,
            onCloseRequest = indicator.controller::onCloseRequest,
            icon = appIcon,
        ) {
            window.minimumSize = Dimension(MIN_WIDTH_PX, MIN_HEIGHT_PX)
            HelpMenu(offered = uninstaller != null) { indicator.controller.onAction(IndicatorAction.UNINSTALL) }
            LaunchedEffect(openRequests) {
                if (openRequests > 0) {
                    // toFront() alone leaves a minimized frame minimized.
                    window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
                    window.toFront()
                }
            }
            App(
                configStore = configStore,
                vpnController = controller,
                diagnosticsLog = diagnostics,
            )
        }
    }
}
