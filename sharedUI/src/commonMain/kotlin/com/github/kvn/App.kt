package com.github.kvn

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.github.kvn.deeplink.DeepLinkImportDialog
import com.github.kvn.diagnostics.DiagnosticsLog
import com.github.kvn.diagnostics.NoDiagnosticsLog
import com.github.kvn.screen.AddConfigScreen
import com.github.kvn.screen.EditConfigScreen
import com.github.kvn.screen.LogsScreen
import com.github.kvn.screen.MainScreen
import com.github.kvn.screen.SettingsScreen
import com.github.kvn.storage.ConfigStore
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.VpnViewModel
import com.github.kvn.vpn.VpnController

private sealed class Screen {
    data object Main : Screen()

    data object AddConfig : Screen()

    data class EditConfig(
        val id: String,
    ) : Screen()

    data object Settings : Screen()

    data object Logs : Screen()
}

/**
 * How far from [Screen.Main] a screen sits, which is what the transition reads
 * to tell a push from a pop. Logs is the only second level: it is entered from
 * Settings and backs out to it.
 */
private val Screen.depth: Int
    get() =
        when (this) {
            Screen.Main -> 0
            Screen.AddConfig, is Screen.EditConfig, Screen.Settings -> 1
            Screen.Logs -> 2
        }

private val ScreenSaver: Saver<Screen, String> =
    Saver(
        save = { screen ->
            when (screen) {
                Screen.Main -> "main"
                Screen.AddConfig -> "add"
                is Screen.EditConfig -> "edit:${screen.id}"
                Screen.Settings -> "settings"
                Screen.Logs -> "logs"
            }
        },
        restore = { token ->
            when {
                token == "main" -> Screen.Main
                token == "add" -> Screen.AddConfig
                token.startsWith("edit:") -> Screen.EditConfig(token.removePrefix("edit:"))
                token == "settings" -> Screen.Settings
                token == "logs" -> Screen.Logs
                else -> Screen.Main
            }
        },
    )

@Composable
fun App(
    configStore: ConfigStore,
    vpnController: VpnController,
    diagnosticsLog: DiagnosticsLog = NoDiagnosticsLog,
    onThemeChanged: @Composable (isDark: Boolean) -> Unit = {},
) {
    // Hoisted above AppTheme, which now needs the stored palette choice. The
    // theme provides MaterialTheme and a Surface and nothing the ViewModel
    // depends on, so nothing else moves.
    val viewModel = viewModel { VpnViewModel(configStore, vpnController) }
    val themeMode by viewModel.themeMode.collectAsState()
    AppTheme(mode = themeMode, onThemeChanged = onThemeChanged) {
        AppContent(viewModel = viewModel, vpnController = vpnController, diagnosticsLog = diagnosticsLog)
    }
}

@Composable
private fun AppContent(
    viewModel: VpnViewModel,
    vpnController: VpnController,
    diagnosticsLog: DiagnosticsLog,
) {
    var currentScreen by rememberSaveable(stateSaver = ScreenSaver) {
        mutableStateOf<Screen>(Screen.Main)
    }

    val backState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
    NavigationBackHandler(
        state = backState,
        isBackEnabled = currentScreen !is Screen.Main,
        // Logs is reached from Settings, so back there returns to Settings;
        // every other screen is one step from Main.
        onBackCompleted = {
            currentScreen = if (currentScreen is Screen.Logs) Screen.Settings else Screen.Main
        },
    )

    AnimatedContent(
        targetState = currentScreen,
        transitionSpec = {
            // Direction from the depths, not from "is it Main": with Logs
            // reached through Settings, backing out is no longer always a
            // return to Main, and a pop that plays the push animation reads as
            // going deeper.
            if (targetState.depth < initialState.depth) {
                (slideInHorizontally { -it / 2 } + fadeIn())
                    .togetherWith(slideOutHorizontally { it / 3 } + fadeOut())
            } else {
                (slideInHorizontally { it / 2 } + fadeIn())
                    .togetherWith(slideOutHorizontally { -it / 3 } + fadeOut())
            }.using(SizeTransform(clip = false))
        },
    ) { screen ->
        ScreenContent(
            screen = screen,
            viewModel = viewModel,
            vpnController = vpnController,
            diagnosticsLog = diagnosticsLog,
            onNavigate = { currentScreen = it },
        )
    }

    DeepLinkImportDialog(
        viewModel = viewModel,
        onImported = { currentScreen = Screen.Main },
    )
}

/** One screen per [Screen] value; [onNavigate] is the only way any of them moves. */
@Composable
private fun ScreenContent(
    screen: Screen,
    viewModel: VpnViewModel,
    vpnController: VpnController,
    diagnosticsLog: DiagnosticsLog,
    onNavigate: (Screen) -> Unit,
) {
    when (screen) {
        Screen.Main ->
            MainScreen(
                viewModel = viewModel,
                vpnController = vpnController,
                onAddConfig = { onNavigate(Screen.AddConfig) },
                onEditConfig = { id -> onNavigate(Screen.EditConfig(id)) },
                onOpenSettings = { onNavigate(Screen.Settings) },
            )
        Screen.AddConfig ->
            AddConfigScreen(
                viewModel = viewModel,
                onBack = { onNavigate(Screen.Main) },
            )
        is Screen.EditConfig ->
            EditConfigScreen(
                viewModel = viewModel,
                configId = screen.id,
                onBack = { onNavigate(Screen.Main) },
            )
        Screen.Settings ->
            SettingsScreen(
                viewModel = viewModel,
                onOpenLogs = { onNavigate(Screen.Logs) },
                onBack = { onNavigate(Screen.Main) },
            )
        Screen.Logs ->
            LogsScreen(
                diagnosticsLog = diagnosticsLog,
                onBack = { onNavigate(Screen.Settings) },
            )
    }
}
