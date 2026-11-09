package com.github.kvn

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.github.kvn.diagnostics.shortProblemReport
import com.github.kvn.platform.reportFacts
import com.github.kvn.screen.AddConfigScreen
import com.github.kvn.screen.EditConfigScreen
import com.github.kvn.screen.LogsScreen
import com.github.kvn.screen.MainScreen
import com.github.kvn.screen.ReportScreen
import com.github.kvn.screen.SettingsScreen
import com.github.kvn.storage.ConfigStore
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.ReportViewModel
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

    data object Report : Screen()
}

/**
 * Where back leads: one level up. Logs is entered from Settings and backs
 * out to it, and the problem report likewise from Logs; every other screen
 * is one step from [Screen.Main].
 */
private val Screen.parent: Screen
    get() =
        when (this) {
            Screen.Report -> Screen.Logs
            Screen.Logs -> Screen.Settings
            Screen.Main, Screen.AddConfig, is Screen.EditConfig, Screen.Settings -> Screen.Main
        }

/**
 * How far from [Screen.Main] a screen sits, which is what the transition reads
 * to tell a push from a pop.
 */
private val Screen.depth: Int
    get() = if (this == Screen.Main) 0 else parent.depth + 1

private val ScreenSaver: Saver<Screen, String> =
    Saver(
        save = { screen ->
            when (screen) {
                Screen.Main -> "main"
                Screen.AddConfig -> "add"
                is Screen.EditConfig -> "edit:${screen.id}"
                Screen.Settings -> "settings"
                Screen.Logs -> "logs"
                Screen.Report -> "report"
            }
        },
        restore = { token ->
            when {
                token == "main" -> Screen.Main
                token == "add" -> Screen.AddConfig
                token.startsWith("edit:") -> Screen.EditConfig(token.removePrefix("edit:"))
                token == "settings" -> Screen.Settings
                token == "logs" -> Screen.Logs
                token == "report" -> Screen.Report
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
    val diagnostics = remember(diagnosticsLog, configStore) { Diagnostics(diagnosticsLog, configStore) }
    AppTheme(mode = themeMode, onThemeChanged = onThemeChanged) {
        AppContent(viewModel = viewModel, vpnController = vpnController, diagnostics = diagnostics)
    }
}

/**
 * What the Logs and Report screens read: the engine log, and the saved
 * configs the report is redacted against. The report reads the store rather
 * than the view model, whose list is empty until its own load has finished.
 */
private class Diagnostics(
    val log: DiagnosticsLog,
    val configStore: ConfigStore,
)

@Composable
private fun AppContent(
    viewModel: VpnViewModel,
    vpnController: VpnController,
    diagnostics: Diagnostics,
) {
    var currentScreen by rememberSaveable(stateSaver = ScreenSaver) {
        mutableStateOf<Screen>(Screen.Main)
    }

    val backState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
    NavigationBackHandler(
        state = backState,
        isBackEnabled = currentScreen !is Screen.Main,
        onBackCompleted = { currentScreen = currentScreen.parent },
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
            diagnostics = diagnostics,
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
    diagnostics: Diagnostics,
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
        Screen.Logs -> {
            val report = reportViewModel(diagnostics)
            LogsScreen(
                diagnosticsLog = diagnostics.log,
                onOpenReport = {
                    report.refresh()
                    onNavigate(Screen.Report)
                },
                onBack = { onNavigate(screen.parent) },
            )
        }
        Screen.Report -> {
            val report = reportViewModel(diagnostics)
            val state by report.state.collectAsState()
            LaunchedEffect(report) { report.buildIfNone() }
            ReportScreen(state = state, onBack = { onNavigate(screen.parent) })
        }
    }
}

/**
 * Holds the problem report across redraws, one for the app like
 * [VpnViewModel]. The tap on the Logs screen asks it for a new report, and
 * the Report screen shows the one it holds.
 */
@Composable
private fun reportViewModel(diagnostics: Diagnostics): ReportViewModel =
    viewModel { ReportViewModel { shortProblemReport(diagnostics.log, diagnostics.configStore, reportFacts()) } }
