import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.window.ComposeUIViewController
import com.github.kvn.App
import com.github.kvn.storage.ConfigStore
import com.github.kvn.vpn.IosVpnController
import eu.anifantakis.lib.ksafe.KSafe
import platform.UIKit.UIApplication
import platform.UIKit.UIStatusBarStyleDarkContent
import platform.UIKit.UIStatusBarStyleLightContent
import platform.UIKit.UIViewController
import platform.UIKit.setStatusBarStyle

fun MainViewController(): UIViewController {
    val configStore = ConfigStore(KSafe())
    val vpnController = IosVpnController()
    return ComposeUIViewController {
        App(
            configStore = configStore,
            vpnController = vpnController,
            onThemeChanged = { ThemeChanged(it) },
        )
    }
}

@Composable
private fun ThemeChanged(isDark: Boolean) {
    LaunchedEffect(isDark) {
        UIApplication.sharedApplication.setStatusBarStyle(
            if (isDark) UIStatusBarStyleDarkContent else UIStatusBarStyleLightContent
        )
    }
}