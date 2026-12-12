package com.github.kvn.deeplink

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.github.kvn.engine.VpnState
import com.github.kvn.screenshots.DemoConfigStore
import com.github.kvn.screenshots.DemoVpnController
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.VpnViewModel
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.cancel
import org.jetbrains.compose.resources.getString
import kotlin.test.AfterTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class DeepLinkImportDialogTest {
    @AfterTest
    fun reset() = DeepLinkHandler.consume()

    @Test
    fun onlyAnUnansweredImportSurvivesRecreation() =
        runComposeUiTest {
            val viewModel =
                VpnViewModel(
                    DemoConfigStore(ConfigSnapshot(probeLatency = false)),
                    DemoVpnController(VpnState.Disconnected),
                )
            val instance = mutableStateOf(0)
            DeepLinkHandler.submit("vless://11111111-2222-4333-8444-555555555555@example.com:443#Pending")
            setContent {
                key(instance.value) { DeepLinkImportDialog(viewModel) {} }
            }
            waitUntil { viewModel.isLoaded.value }
            onNodeWithText("Pending", substring = true).assertExists()
            instance.value++
            onNodeWithText("Pending", substring = true).assertExists()
            onNodeWithText(getString(Res.string.cancel)).performClick()
            instance.value++
            onNodeWithText("Pending", substring = true).assertDoesNotExist()
        }
}
