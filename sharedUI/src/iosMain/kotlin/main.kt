import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.uikit.LocalUIViewController
import androidx.compose.ui.window.ComposeUIViewController
import com.github.kvn.App
import com.github.kvn.diagnostics.IosDiagnosticsLog
import com.github.kvn.storage.KSafeConfigStore
import com.github.kvn.vpn.IosVpnBridge
import com.github.kvn.vpn.IosVpnController
import com.github.kvn.vpn.TrafficStatsSnapshot
import eu.anifantakis.lib.ksafe.KSafe
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIViewController

/**
 * Creates the main view controller for the iOS app.
 *
 * @param vpnBridge Bridge created via [createIosVpnBridge] from Swift.
 *   If null, a stub controller is used (for previews/testing).
 */
fun MainViewController(vpnBridge: IosVpnBridge? = null): UIViewController {
    val configStore = KSafeConfigStore(KSafe())
    val vpnController =
        if (vpnBridge != null) {
            IosVpnController(vpnBridge)
        } else {
            // Stub for SwiftUI previews or when VPN entitlements are unavailable
            IosVpnController(StubVpnBridge())
        }
    return ComposeUIViewController {
        App(
            configStore = configStore,
            vpnController = vpnController,
            diagnosticsLog = IosDiagnosticsLog(),
            onThemeChanged = { ThemeChanged(it) },
        )
    }
}

/** No-op bridge for previews and simulators where NEVPNManager is unavailable. */
private class StubVpnBridge : IosVpnBridge {
    override fun writeConfig(
        yaml: String,
        dnsServers: String,
    ) {}

    override fun startTunnel() {}

    override fun stopTunnel() {}

    override fun currentStatus(): Int = 1 // NEVPNStatusDisconnected

    override fun onStatusChanged(callback: (Int) -> Unit) {}

    override fun lastError(): String? = null

    override fun currentTrafficStats(): TrafficStatsSnapshot? = null
}

/**
 * Puts the whole UIKit layer on the palette Compose drew, not just Compose.
 *
 * `overrideUserInterfaceStyle` is what actually moves: the status bar under the
 * default view-controller-based appearance, and anything presented from this
 * controller — the keyboard, alerts, the share sheet — inherit the trait. The
 * deprecated `setStatusBarStyle` beneath it is a no-op unless the app opts into
 * application-based status bar appearance, which is why a Dark override on a
 * light phone used to leave dark clock and battery glyphs on a dark screen.
 *
 * Until this app could disagree with the system, none of it could diverge.
 */
@Composable
private fun ThemeChanged(isDark: Boolean) {
    // From the composition rather than a handle threaded in from the factory:
    // capturing the controller there meant a lateinit read from inside its own
    // content lambda, which is only safe for as long as Compose keeps deferring
    // that lambda past construction.
    val controller = LocalUIViewController.current
    LaunchedEffect(isDark, controller) {
        val style =
            if (isDark) {
                UIUserInterfaceStyle.UIUserInterfaceStyleDark
            } else {
                UIUserInterfaceStyle.UIUserInterfaceStyleLight
            }
        controller.overrideUserInterfaceStyle = style
        controller.view.window?.overrideUserInterfaceStyle = style
        controller.setNeedsStatusBarAppearanceUpdate()
    }
}
