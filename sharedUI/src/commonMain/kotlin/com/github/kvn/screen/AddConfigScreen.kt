package com.github.kvn.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.github.kvn.theme.VpnOrange
import com.github.kvn.viewmodel.ServerConfig
import com.github.kvn.viewmodel.VpnViewModel
import kotlinx.coroutines.delay
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.add_server
import kvn.sharedui.generated.resources.ic_arrow_back
import kvn.sharedui.generated.resources.ic_content_paste
import kvn.sharedui.generated.resources.ic_edit
import kvn.sharedui.generated.resources.ic_qr_code_scanner
import kvn.sharedui.generated.resources.address_hint
import kvn.sharedui.generated.resources.coming_soon
import kvn.sharedui.generated.resources.manual_entry
import kvn.sharedui.generated.resources.manual_entry_subtitle
import kvn.sharedui.generated.resources.name_hint
import kvn.sharedui.generated.resources.paste_clipboard
import kvn.sharedui.generated.resources.paste_clipboard_subtitle
import kvn.sharedui.generated.resources.port_hint
import kvn.sharedui.generated.resources.save
import kvn.sharedui.generated.resources.scan_qr_code
import kvn.sharedui.generated.resources.scan_qr_subtitle
import kvn.sharedui.generated.resources.uuid_hint
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddConfigScreen(
    viewModel: VpnViewModel,
    onBack: () -> Unit,
) {
    var showManualForm by remember { mutableStateOf(false) }

    // Staggered entry animation
    var card1Visible by remember { mutableStateOf(false) }
    var card2Visible by remember { mutableStateOf(false) }
    var card3Visible by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        card1Visible = true
        delay(80.milliseconds)
        card2Visible = true
        delay(80.milliseconds)
        card3Visible = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(Res.string.add_server),
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = vectorResource(Res.drawable.ic_arrow_back),
                            contentDescription = null,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                ),
            )
        },
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(8.dp))

            // Paste from clipboard
            AnimatedVisibility(
                visible = card1Visible,
                enter = slideInVertically(
                    spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
                ) { it / 3 } + fadeIn(),
            ) {
                ActionCard(
                    icon = vectorResource(Res.drawable.ic_content_paste),
                    title = stringResource(Res.string.paste_clipboard),
                    subtitle = stringResource(Res.string.paste_clipboard_subtitle),
                    onClick = {
                        // Stub: clipboard paste will be implemented by networking team
                    },
                )
            }

            // Scan QR code
            AnimatedVisibility(
                visible = card2Visible,
                enter = slideInVertically(
                    spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
                ) { it / 3 } + fadeIn(),
            ) {
                ActionCard(
                    icon = vectorResource(Res.drawable.ic_qr_code_scanner),
                    title = stringResource(Res.string.scan_qr_code),
                    subtitle = stringResource(Res.string.scan_qr_subtitle),
                    badge = stringResource(Res.string.coming_soon),
                    onClick = { /* QR scanning requires platform-specific camera APIs */ },
                )
            }

            // Manual entry
            AnimatedVisibility(
                visible = card3Visible,
                enter = slideInVertically(
                    spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
                ) { it / 3 } + fadeIn(),
            ) {
                ActionCard(
                    icon = vectorResource(Res.drawable.ic_edit),
                    title = stringResource(Res.string.manual_entry),
                    subtitle = stringResource(Res.string.manual_entry_subtitle),
                    onClick = { showManualForm = !showManualForm },
                )
            }

            // Manual entry form
            AnimatedVisibility(
                visible = showManualForm,
                enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                exit = shrinkVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeOut(),
            ) {
                ManualEntryForm(
                    onSave = { config ->
                        viewModel.addConfig(config)
                        onBack()
                    },
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ActionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String? = null,
    onClick: () -> Unit,
) {
    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = VpnOrange,
                modifier = Modifier.size(28.dp),
            )

            Spacer(Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    if (badge != null) {
                        Badge(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalUuidApi::class)
@Composable
private fun ManualEntryForm(
    onSave: (ServerConfig) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var uuid by remember { mutableStateOf("") }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(Res.string.name_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text(stringResource(Res.string.address_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter { c -> c.isDigit() } },
                    label = { Text(stringResource(Res.string.port_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )

                OutlinedTextField(
                    value = uuid,
                    onValueChange = { uuid = it },
                    label = { Text(stringResource(Res.string.uuid_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(2f),
                    shape = RoundedCornerShape(12.dp),
                )
            }

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = {
                    if (name.isNotBlank() && address.isNotBlank()) {
                        onSave(
                            ServerConfig(
                                id = Uuid.random().toString(),
                                name = name.trim(),
                                address = address.trim(),
                                port = port.toIntOrNull() ?: 443,
                                uuid = uuid.trim(),
                            ),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = VpnOrange),
                enabled = name.isNotBlank() && address.isNotBlank(),
            ) {
                Text(
                    text = stringResource(Res.string.save),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
    }
}
