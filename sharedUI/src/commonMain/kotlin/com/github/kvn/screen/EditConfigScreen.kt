package com.github.kvn.screen

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.kvn.component.ConfigForm
import com.github.kvn.viewmodel.VpnViewModel
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.back
import kvn.sharedui.generated.resources.edit_server
import kvn.sharedui.generated.resources.ic_arrow_back
import kvn.sharedui.generated.resources.save
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

@OptIn(ExperimentalMaterial3Api::class)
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
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(Res.string.edit_server),
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = vectorResource(Res.drawable.ic_arrow_back),
                            contentDescription = stringResource(Res.string.back),
                        )
                    }
                },
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                    ),
            )
        },
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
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
