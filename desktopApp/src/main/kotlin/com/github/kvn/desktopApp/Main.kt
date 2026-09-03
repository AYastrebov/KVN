package com.github.kvn.desktopApp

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
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.DesktopVpnController
import com.github.kvn.desktopApp.vpn.EngineLog
import com.github.kvn.desktopApp.vpn.SimulatedEngine
import com.github.kvn.engine.LogFileStore
import com.github.kvn.storage.KSafeConfigStore
import eu.anifantakis.lib.ksafe.KSafe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.awt.Dimension
import javax.imageio.ImageIO

private const val WINDOW_WIDTH_DP = 800
private const val WINDOW_HEIGHT_DP = 600
private const val MIN_WIDTH_PX = 350
private const val MIN_HEIGHT_PX = 600
private const val APP_ICON_RESOURCE = "/app-icon.png"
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

fun main() {
    val paths = DesktopPaths.forCurrentUser().ensureExists()
    val store = LogFileStore(paths.logDir)
    // Process-lifetime scope: the app has no shutdown hook to run, and the JVM
    // process exiting (window close → exitApplication) tears this down with it.
    val scope = appScope()
    val controller = DesktopVpnController(SimulatedEngine(scope), paths, EngineLog(store), scope)
    val configStore = KSafeConfigStore(KSafe())
    val diagnostics = DesktopDiagnosticsLog(store)
    val appIcon = loadAppIcon()

    application {
        Window(
            title = "KVN",
            state = rememberWindowState(width = WINDOW_WIDTH_DP.dp, height = WINDOW_HEIGHT_DP.dp),
            onCloseRequest = ::exitApplication,
            icon = appIcon,
        ) {
            window.minimumSize = Dimension(MIN_WIDTH_PX, MIN_HEIGHT_PX)
            App(
                configStore = configStore,
                vpnController = controller,
                diagnosticsLog = diagnostics,
            )
        }
    }
}
