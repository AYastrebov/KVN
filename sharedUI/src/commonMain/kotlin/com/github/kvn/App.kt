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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.github.kvn.deeplink.DeepLinkHandler
import com.github.kvn.engine.parseShareLink
import com.github.kvn.screen.AddConfigScreen
import com.github.kvn.screen.EditConfigScreen
import com.github.kvn.screen.MainScreen
import com.github.kvn.storage.ConfigStore
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.VpnViewModel
import com.github.kvn.vpn.VpnController
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private sealed class Screen {
    data object Main : Screen()
    data object AddConfig : Screen()
    data class EditConfig(val id: String) : Screen()
}

private val ScreenSaver: Saver<Screen, String> = Saver(
    save = { screen ->
        when (screen) {
            Screen.Main -> "main"
            Screen.AddConfig -> "add"
            is Screen.EditConfig -> "edit:${screen.id}"
        }
    },
    restore = { token ->
        when {
            token == "main" -> Screen.Main
            token == "add" -> Screen.AddConfig
            token.startsWith("edit:") -> Screen.EditConfig(token.removePrefix("edit:"))
            else -> Screen.Main
        }
    },
)

@OptIn(ExperimentalUuidApi::class)
@Composable
fun App(
    configStore: ConfigStore,
    vpnController: VpnController,
    onThemeChanged: @Composable (isDark: Boolean) -> Unit = {},
) = AppTheme(onThemeChanged) {
    val viewModel = viewModel { VpnViewModel(configStore, vpnController) }
    var currentScreen by rememberSaveable(stateSaver = ScreenSaver) {
        mutableStateOf<Screen>(Screen.Main)
    }

    val pendingLink by DeepLinkHandler.pending.collectAsState()
    val isLoaded by viewModel.isLoaded.collectAsState()
    LaunchedEffect(pendingLink, isLoaded) {
        // Wait until the persisted snapshot has loaded — otherwise the async load
        // in VpnViewModel.init will clobber the deeplink-added config when it lands.
        if (!isLoaded) return@LaunchedEffect
        val url = pendingLink ?: return@LaunchedEffect
        DeepLinkHandler.consume()
        val parsed = runCatching { parseShareLink(url) }.getOrNull() ?: return@LaunchedEffect
        viewModel.addConfig(
            SavedConfig(
                id = Uuid.random().toString(),
                displayName = parsed.tag?.takeIf { it.isNotBlank() }
                    ?: "${parsed.host}:${parsed.port}",
                vlessUrl = url.trim(),
            ),
        )
        currentScreen = Screen.Main
    }

    AnimatedContent(
        targetState = currentScreen,
        transitionSpec = {
            when (targetState) {
                is Screen.Main -> {
                    (slideInHorizontally { -it / 2 } + fadeIn())
                        .togetherWith(slideOutHorizontally { it / 3 } + fadeOut())
                }
                else -> {
                    (slideInHorizontally { it / 2 } + fadeIn())
                        .togetherWith(slideOutHorizontally { -it / 3 } + fadeOut())
                }
            }.using(SizeTransform(clip = false))
        },
    ) { screen ->
        when (screen) {
            Screen.Main -> MainScreen(
                viewModel = viewModel,
                vpnController = vpnController,
                onAddConfig = { currentScreen = Screen.AddConfig },
                onEditConfig = { id -> currentScreen = Screen.EditConfig(id) },
            )
            Screen.AddConfig -> AddConfigScreen(
                viewModel = viewModel,
                onBack = { currentScreen = Screen.Main },
            )
            is Screen.EditConfig -> EditConfigScreen(
                viewModel = viewModel,
                configId = screen.id,
                onBack = { currentScreen = Screen.Main },
            )
        }
    }
}
