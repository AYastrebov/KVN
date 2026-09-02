import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.window.ComposeUIViewController
import com.github.kvn.App
import com.github.kvn.diagnostics.IosDiagnosticsLog
import com.github.kvn.storage.KSafeConfigStore
import com.github.kvn.vpn.IosVpnBridge
import com.github.kvn.vpn.IosVpnController
import com.github.kvn.vpn.TrafficStatsSnapshot
import eu.anifantakis.lib.ksafe.KSafe
import platform.UIKit.UIApplication
import platform.UIKit.UIStatusBarStyleDarkContent
import platform.UIKit.UIStatusBarStyleLightContent
import platform.UIKit.UIViewController
import platform.UIKit.setStatusBarStyle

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

@Composable
private fun ThemeChanged(isDark: Boolean) {
    LaunchedEffect(isDark) {
        UIApplication.sharedApplication.setStatusBarStyle(
            // DarkContent = dark icons (for light backgrounds)
            // LightContent = light icons (for dark backgrounds)
            if (isDark) UIStatusBarStyleLightContent else UIStatusBarStyleDarkContent,
        )
    }
}
