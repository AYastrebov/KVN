package com.github.kvn.desktopApp.tray

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.TrayState
import androidx.compose.ui.window.isTraySupported
import com.github.kvn.desktopApp.daemon.DaemonPaths
import com.github.kvn.desktopApp.daemon.UNINSTALL_SCRIPT
import com.github.kvn.desktopApp.uninstall.MacUninstaller
import com.github.kvn.desktopApp.vpn.EngineLog
import com.github.kvn.storage.ConfigStore
import com.github.kvn.vpn.VpnController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import java.awt.Desktop
import java.awt.desktop.AppReopenedListener

/**
 * Puts the chosen renderer in the application scope and keeps it fed with
 * the controller's state. SNI is a plain object driven by effects; AWT is a
 * composable of its own.
 */
@Composable
fun ApplicationScope.StatusIndicatorHost(
    kind: IndicatorKind,
    bus: SessionBus?,
    trayState: TrayState,
    controller: IndicatorController,
) {
    val state by controller.state.collectAsState()
    when (kind) {
        IndicatorKind.SNI -> {
            val sni = remember { SniStatusIndicator(checkNotNull(bus), state, controller::onAction) }
            controller.indicatorAvailable = { sni.available }
            LaunchedEffect(state) { sni.update(state) }
            DisposableEffect(sni) { onDispose { sni.close() } }
        }
        IndicatorKind.AWT -> AwtTrayIndicator(state, trayState, controller::onAction)
        IndicatorKind.NONE -> Unit
    }
}

/** Everything `main()` needs to show the indicator: which kind, the bus if any, the AWT state, the controller. */
class IndicatorSetup(
    val kind: IndicatorKind,
    val bus: SessionBus?,
    val trayState: TrayState,
    val controller: IndicatorController,
)

/**
 * Chooses the indicator by capability — a StatusNotifierWatcher on the
 * session bus, else AWT's tray, else none — never by OS name, and builds the
 * controller. The log line is how a user on GNOME without the AppIndicator
 * extension learns why there is no icon. Blocking on the string load is
 * fine here: this runs from `main()` before there is a window.
 */
internal fun setUpIndicator(
    vpn: VpnController,
    adopted: StateFlow<Boolean>,
    configStore: ConfigStore,
    engineLog: EngineLog,
    scope: CoroutineScope,
    /** Null means no Uninstall entry; see [uninstallOfferedFor]. */
    uninstaller: MacUninstaller? = null,
): IndicatorSetup {
    val bus = SessionBus.connectOrNull()
    val kind =
        selectIndicatorKind(
            sniWatcherPresent = bus?.hasOwner(WATCHER_NAME) == true,
            awtTraySupported = isTraySupported,
        )
    engineLog.append(indicatorLogLine(kind, hasBus = bus != null))
    val trayState = TrayState()
    val words = runBlocking { loadTrayStrings() }
    val controller =
        IndicatorController(
            vpn = vpn,
            configStore = configStore,
            adopted = adopted,
            notifier = notifierFor(kind, bus, trayState),
            kind = kind,
            words = words,
            scope = scope,
            uninstallOffered = uninstaller != null,
        )
    controller.quitPrompt = { confirmedLive -> QuitPrompt.ask(words.quit, confirmedLive) }
    controller.uninstallPrompt = { tunnelUp, helperInstalled ->
        UninstallPrompt.ask(words.uninstall, tunnelUp, helperInstalled)
    }
    if (uninstaller != null) {
        controller.performUninstall = uninstaller::uninstall
        controller.helperInstalled = uninstaller::helperInstalled
        // Trash first, then the dialog: the Swing classes it needs are already loaded by the confirmation.
        controller.uninstalled = { hadHelper, routesMayRemain ->
            UninstallPrompt.finished(words.uninstall, uninstaller.trashBundle(), hadHelper, routesMayRemain)
        }
    }
    controller.uninstallFailed = { detail, helperRemoved ->
        UninstallPrompt.failed(words.uninstall, detail, helperRemoved)
    }
    registerReopenHandler { controller.onAction(IndicatorAction.OPEN) }
    return IndicatorSetup(kind, bus, trayState, controller)
}

/**
 * Uninstall KVN is a macOS entry: Windows and Linux leave removal to their
 * package managers. It needs the bundled script, which a development run lacks.
 */
internal fun uninstallOfferedFor(
    osName: String,
    scriptPresent: Boolean,
): Boolean = osName.startsWith("Mac") && scriptPresent

/** The macOS uninstaller, or null where the entry is not offered. */
internal fun macUninstallerFor(osName: String): MacUninstaller? =
    if (uninstallOfferedFor(osName, DaemonPaths.bundledResource(UNINSTALL_SCRIPT) != null)) MacUninstaller() else null

/** The one line the engine log gets, so a user on GNOME without the extension can read why there is no icon. */
internal fun indicatorLogLine(
    kind: IndicatorKind,
    hasBus: Boolean,
): String =
    when (kind) {
        IndicatorKind.SNI -> "status indicator: StatusNotifierItem on the session bus"
        IndicatorKind.AWT -> "status indicator: AWT tray"
        IndicatorKind.NONE -> {
            val why =
                if (hasBus) {
                    "no StatusNotifierWatcher on the session bus (on GNOME the AppIndicator extension provides one)"
                } else {
                    "no session bus"
                }
            "status indicator: none ($why, and no AWT tray); notifications " +
                if (hasBus) "still go through the session bus" else "are off"
        }
    }

/**
 * Notifications go through the session bus wherever there is one — with or
 * without a tray, which is the stock-GNOME case — and through the AWT tray
 * where that is what showed up.
 */
internal fun notifierFor(
    kind: IndicatorKind,
    bus: SessionBus?,
    trayState: TrayState,
): Notifier =
    when {
        bus != null -> DbusNotifier(bus)
        kind == IndicatorKind.AWT -> TrayNotifier(trayState)
        else -> NoNotifier
    }

/** macOS: a click on the Dock icon while the window is hidden reopens it. A no-op where the event does not exist. */
internal fun registerReopenHandler(onReopen: () -> Unit) {
    if (!Desktop.isDesktopSupported()) return
    val desktop = Desktop.getDesktop()
    if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED)) {
        desktop.addAppEventListener(AppReopenedListener { onReopen() })
    }
}
