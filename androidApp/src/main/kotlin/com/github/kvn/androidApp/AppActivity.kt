package com.github.kvn.androidApp

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowInsetsControllerCompat
import com.github.kvn.App
import com.github.kvn.androidApp.vpn.AndroidDiagnosticsLog
import com.github.kvn.androidApp.vpn.rememberAndroidVpnController
import com.github.kvn.deeplink.DeepLinkHandler
import com.github.kvn.storage.KSafeConfigStore

class AppActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleDeepLink(intent)
        val configStore = KSafeConfigStore(KvnApplication.from(this).kSafe)
        val diagnosticsLog = AndroidDiagnosticsLog(applicationContext)
        setContent {
            val vpnController = rememberAndroidVpnController()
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

@Composable
private fun ThemeChanged(isDark: Boolean) {
    val view = LocalView.current
    LaunchedEffect(isDark) {
        val window = (view.context as Activity).window
        WindowInsetsControllerCompat(window, window.decorView).apply {
            // Light bars = dark icons → used on light backgrounds (when NOT dark theme)
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }
}
