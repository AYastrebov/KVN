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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.kvn.clipboard.readPlainText
import com.github.kvn.component.ConfigForm
import com.github.kvn.engine.parseVlessUrl
import com.github.kvn.qr.rememberQrScanner
import com.github.kvn.theme.VpnOrange
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.VpnViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.add_server
import kvn.sharedui.generated.resources.clipboard_empty
import kvn.sharedui.generated.resources.config_already_added
import kvn.sharedui.generated.resources.ic_arrow_back
import kvn.sharedui.generated.resources.ic_content_paste
import kvn.sharedui.generated.resources.ic_edit
import kvn.sharedui.generated.resources.ic_qr_code_scanner
import kvn.sharedui.generated.resources.invalid_vless_url
import kvn.sharedui.generated.resources.manual_entry
import kvn.sharedui.generated.resources.manual_entry_subtitle
import kvn.sharedui.generated.resources.paste_clipboard
import kvn.sharedui.generated.resources.paste_clipboard_subtitle
import kvn.sharedui.generated.resources.qr_scan_cancelled
import kvn.sharedui.generated.resources.save
import kvn.sharedui.generated.resources.scan_qr_code
import kvn.sharedui.generated.resources.scan_qr_subtitle
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalMaterial3Api::class, ExperimentalUuidApi::class)
@Composable
fun AddConfigScreen(
    viewModel: VpnViewModel,
    onBack: () -> Unit,
) {
    var showManualForm by remember { mutableStateOf(false) }

    val clipboard = LocalClipboard.current
    val qrScanner = rememberQrScanner()
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val invalidVlessMessage = stringResource(Res.string.invalid_vless_url)
    val emptyClipboardMessage = stringResource(Res.string.clipboard_empty)
    val qrCancelledMessage = stringResource(Res.string.qr_scan_cancelled)
    val alreadyAddedMessage = stringResource(Res.string.config_already_added)

    fun importFromUrl(url: String) {
        val parsed = runCatching { parseVlessUrl(url.trim()) }.getOrNull()
        if (parsed == null) {
            coroutineScope.launch { snackbarHostState.showSnackbar(invalidVlessMessage) }
            return
        }
        val saved =
            SavedConfig(
                id = Uuid.random().toString(),
                displayName = parsed.tag?.takeIf { it.isNotBlank() } ?: "${parsed.host}:${parsed.port}",
                vlessUrl = url.trim(),
            )
        if (!viewModel.addConfig(saved)) {
            coroutineScope.launch { snackbarHostState.showSnackbar(alreadyAddedMessage) }
            return
        }
        onBack()
    }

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
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                    ),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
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

            // Paste from clipboard
            AnimatedVisibility(
                visible = card1Visible,
                enter =
                    slideInVertically(
                        spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
                    ) { it / 3 } + fadeIn(),
            ) {
                ActionCard(
                    icon = vectorResource(Res.drawable.ic_content_paste),
                    title = stringResource(Res.string.paste_clipboard),
                    subtitle = stringResource(Res.string.paste_clipboard_subtitle),
                    onClick = {
                        coroutineScope.launch {
                            val text = clipboard.readPlainText()?.trim().orEmpty()
                            if (text.isEmpty()) {
                                snackbarHostState.showSnackbar(emptyClipboardMessage)
                            } else {
                                importFromUrl(text)
                            }
                        }
                    },
                )
            }

            // Scan QR code — only rendered on platforms with a native scanner
            if (qrScanner != null) {
                AnimatedVisibility(
                    visible = card2Visible,
                    enter =
                        slideInVertically(
                            spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
                        ) { it / 3 } + fadeIn(),
                ) {
                    ActionCard(
                        icon = vectorResource(Res.drawable.ic_qr_code_scanner),
                        title = stringResource(Res.string.scan_qr_code),
                        subtitle = stringResource(Res.string.scan_qr_subtitle),
                        onClick = {
                            coroutineScope.launch {
                                val scanned = qrScanner.scan()
                                if (scanned == null) {
                                    snackbarHostState.showSnackbar(qrCancelledMessage)
                                } else {
                                    importFromUrl(scanned)
                                }
                            }
                        },
                    )
                }
            }

            // Manual entry
            AnimatedVisibility(
                visible = card3Visible,
                enter =
                    slideInVertically(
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

            AnimatedVisibility(
                visible = showManualForm,
                enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                exit = shrinkVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeOut(),
            ) {
                ConfigForm(
                    saveLabel = stringResource(Res.string.save),
                    onSave = { config ->
                        if (viewModel.addConfig(config)) {
                            onBack()
                        } else {
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar(alreadyAddedMessage)
                            }
                        }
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
    onClick: () -> Unit,
) {
    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            modifier =
                Modifier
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
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
