package com.github.kvn

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.viewmodel.compose.viewModel
import com.github.kvn.screen.AddConfigScreen
import com.github.kvn.screen.MainScreen
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.VpnViewModel

private enum class Screen { Main, AddConfig }

@Preview
@Composable
fun App(
    onThemeChanged: @Composable (isDark: Boolean) -> Unit = {},
) = AppTheme(onThemeChanged) {
    val viewModel = viewModel { VpnViewModel() }
    var currentScreen by rememberSaveable { mutableStateOf(Screen.Main) }

    AnimatedContent(
        targetState = currentScreen,
        transitionSpec = {
            when {
                targetState == Screen.AddConfig -> {
                    (slideInHorizontally { it / 2 } + fadeIn())
                        .togetherWith(slideOutHorizontally { -it / 3 } + fadeOut())
                }
                else -> {
                    (slideInHorizontally { -it / 2 } + fadeIn())
                        .togetherWith(slideOutHorizontally { it / 3 } + fadeOut())
                }
            }.using(SizeTransform(clip = false))
        },
    ) { screen ->
        when (screen) {
            Screen.Main -> MainScreen(
                viewModel = viewModel,
                onAddConfig = { currentScreen = Screen.AddConfig },
            )
            Screen.AddConfig -> AddConfigScreen(
                viewModel = viewModel,
                onBack = { currentScreen = Screen.Main },
            )
        }
    }
}
