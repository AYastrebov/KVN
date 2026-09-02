package com.github.kvn.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.kvn.component.BackTopBar
import com.github.kvn.component.ConfigForm
import com.github.kvn.layout.contentWidth
import com.github.kvn.viewmodel.VpnViewModel
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.edit_server
import kvn.sharedui.generated.resources.save
import org.jetbrains.compose.resources.stringResource

@Composable
fun EditConfigScreen(
    viewModel: VpnViewModel,
    configId: String,
    onBack: () -> Unit,
) {
    val configs by viewModel.configs.collectAsState()
    val target = configs.firstOrNull { it.id == configId }

    if (target == null) {
        // Config was deleted while we were navigating — fall back to Main.
        onBack()
        return
    }

    Scaffold(
        topBar = {
            BackTopBar(title = stringResource(Res.string.edit_server), onBack = onBack)
        },
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier =
                    Modifier
                        // Before fillMaxSize, not after: fillMaxSize pins the
                        // minimum width to the parent's, and a later widthIn
                        // cannot pull it back down.
                        .contentWidth()
                        .fillMaxSize()
                        .padding(horizontal = 20.dp)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Spacer(Modifier.height(8.dp))

                ConfigForm(
                    saveLabel = stringResource(Res.string.save),
                    onSave = { updated ->
                        viewModel.updateConfig(updated)
                        onBack()
                    },
                    initial = target,
                )

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
