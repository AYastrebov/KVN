package com.github.kvn.desktopApp

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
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

private const val WINDOW_WIDTH_DP = 800
private const val WINDOW_HEIGHT_DP = 600
private const val MIN_WIDTH_PX = 350
private const val MIN_HEIGHT_PX = 600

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

    application {
        Window(
            title = "KVN",
            state = rememberWindowState(width = WINDOW_WIDTH_DP.dp, height = WINDOW_HEIGHT_DP.dp),
            onCloseRequest = ::exitApplication,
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
