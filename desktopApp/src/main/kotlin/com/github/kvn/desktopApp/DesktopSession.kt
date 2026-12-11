package com.github.kvn.desktopApp

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import co.touchlab.kermit.Logger
import com.github.kvn.App
import com.github.kvn.desktopApp.diagnostics.DesktopDiagnosticsLog
import com.github.kvn.desktopApp.tray.HelpMenu
import com.github.kvn.desktopApp.tray.IndicatorAction
import com.github.kvn.desktopApp.tray.IndicatorSetup
import com.github.kvn.desktopApp.tray.StatusIndicatorHost
import com.github.kvn.desktopApp.tray.setUpIndicator
import com.github.kvn.desktopApp.uninstall.MacUninstaller
import com.github.kvn.desktopApp.vpn.EngineLog
import com.github.kvn.engine.LogFileStore
import com.github.kvn.session.TunnelController
import com.github.kvn.session.TunnelEngine
import com.github.kvn.storage.ConfigStore
import kotlinx.coroutines.CoroutineScope
import java.awt.Dimension
import java.awt.Frame
import javax.imageio.ImageIO

private const val WINDOW_WIDTH_DP = 800
private const val WINDOW_HEIGHT_DP = 600
private const val MIN_WIDTH_PX = 350
private const val MIN_HEIGHT_PX = 600
private const val APP_ICON_RESOURCE = "/app-icon.png"

private val log = Logger.withTag("KVN/Desktop/Window")

/** What the window and the status indicator are built from, for a user's launch and for [runTraining] alike. */
internal class DesktopSession(
    val controller: TunnelController,
    val configStore: ConfigStore,
    val diagnostics: DesktopDiagnosticsLog,
    val indicator: IndicatorSetup,
    val uninstallOffered: Boolean,
)

/** Builds a [DesktopSession] over an engine and a store already chosen. */
internal fun openSession(
    engine: TunnelEngine,
    configStore: ConfigStore,
    store: LogFileStore,
    scope: CoroutineScope,
    uninstaller: MacUninstaller?,
): DesktopSession {
    val engineLog = EngineLog(store)
    val controller = TunnelController(engine, engineLog, scope)
    return DesktopSession(
        controller = controller,
        configStore = configStore,
        diagnostics = DesktopDiagnosticsLog(store),
        // The status indicator — see setUpIndicator for the choice it makes.
        indicator =
            setUpIndicator(
                controller,
                controller.adopted,
                configStore,
                engineLog,
                scope,
                uninstaller = uninstaller,
            ),
        uninstallOffered = uninstaller != null,
    )
}

/**
 * Shows KVN's window and status indicator. Does not return: leaving the app
 * ends the process. [onShown] runs when the window is first on screen, with the
 * call that leaves the app.
 */
internal fun showWindow(
    session: DesktopSession,
    instance: SingleInstance,
    onShown: (suspend (exit: () -> Unit) -> Unit)? = null,
) {
    val appIcon = loadAppIcon()
    val indicator = session.indicator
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
            HelpMenu(offered = session.uninstallOffered) { indicator.controller.onAction(IndicatorAction.UNINSTALL) }
            LaunchedEffect(openRequests) {
                if (openRequests > 0) {
                    // toFront() alone leaves a minimized frame minimized.
                    window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
                    window.toFront()
                }
            }
            if (onShown != null) {
                LaunchedEffect(Unit) {
                    while (!window.isShowing) withFrameNanos { }
                    onShown(::exitApplication)
                }
            }
            App(
                configStore = session.configStore,
                vpnController = session.controller,
                diagnosticsLog = session.diagnostics,
            )
        }
    }
}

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
