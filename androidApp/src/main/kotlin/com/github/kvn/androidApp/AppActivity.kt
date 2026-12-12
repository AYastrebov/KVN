package com.github.kvn.androidApp

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowInsetsControllerCompat
import com.github.kvn.App
import com.github.kvn.androidApp.tile.TileOffer
import com.github.kvn.androidApp.vpn.AndroidDiagnosticsLog
import com.github.kvn.androidApp.vpn.VpnConsent
import com.github.kvn.androidApp.vpn.rememberAndroidVpnController
import com.github.kvn.deeplink.DeepLinkHandler
import com.github.kvn.storage.KSafeConfigStore

class AppActivity : ComponentActivity() {
    private val vpnConsent by viewModels<VpnConsent>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Android reuses the launch intent on recreation. Unanswered links stay in DeepLinkHandler
        if (savedInstanceState == null) handleDeepLink(intent)
        TileOffer.watch(this)
        val configStore = KSafeConfigStore(KvnApplication.from(this).kSafe)
        val diagnosticsLog = AndroidDiagnosticsLog(applicationContext)
        setContent {
            val vpnController = rememberAndroidVpnController(vpnConsent)
            App(
                configStore = configStore,
                vpnController = vpnController,
                diagnosticsLog = diagnosticsLog,
                onThemeChanged = { ThemeChanged(it) },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val url = intent.dataString ?: return
        DeepLinkHandler.submit(url)
    }
}

/**
 * Keeps the system bars in step with the palette the app actually drew.
 *
 * The scrim is re-applied here, not just the icon lightness. `enableEdgeToEdge`
 * in `onCreate` picks its navigation-bar scrim from the *system* night mode,
 * which is no longer the same question as the app's theme: on API 26-28, where
 * that scrim is a real colour rather than transparent, a Dark override on a
 * light phone left near-white icons on the near-white light scrim. From API 29
 * the bar is transparent and only the icon lightness matters.
 */
@Composable
private fun ThemeChanged(isDark: Boolean) {
    val view = LocalView.current
    LaunchedEffect(isDark) {
        val activity = view.context as ComponentActivity
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { isDark },
            navigationBarStyle =
                SystemBarStyle.auto(LIGHT_NAV_BAR_SCRIM, DARK_NAV_BAR_SCRIM) { isDark },
        )
        val window = activity.window
        WindowInsetsControllerCompat(window, window.decorView).apply {
            // Light bars = dark icons → used on light backgrounds (when NOT dark theme)
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }
}

// androidx.activity's own defaults, spelled out because detectDarkMode has to
// come from the app's theme rather than the system's.
private const val LIGHT_NAV_BAR_SCRIM = 0xE6FFFFFF.toInt()
private const val DARK_NAV_BAR_SCRIM = 0x801B1B1B.toInt()
