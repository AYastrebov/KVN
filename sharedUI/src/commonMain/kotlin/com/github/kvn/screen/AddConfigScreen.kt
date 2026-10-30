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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.kvn.clipboard.readPlainText
import com.github.kvn.component.BackTopBar
import com.github.kvn.component.ConfigForm
import com.github.kvn.file.PickedFile
import com.github.kvn.file.holdsSeveralServers
import com.github.kvn.file.rememberConfigFilePicker
import com.github.kvn.layout.contentWidth
import com.github.kvn.qr.rememberQrScanner
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.VpnViewModel
import com.github.kvn.viewmodel.VpnViewModel.ImportResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.add_server
import kvn.sharedui.generated.resources.clipboard_empty
import kvn.sharedui.generated.resources.config_already_added
import kvn.sharedui.generated.resources.config_file_several_servers
import kvn.sharedui.generated.resources.config_file_unreadable
import kvn.sharedui.generated.resources.ic_content_paste
import kvn.sharedui.generated.resources.ic_description
import kvn.sharedui.generated.resources.ic_edit
import kvn.sharedui.generated.resources.ic_qr_code_scanner
import kvn.sharedui.generated.resources.import_file
import kvn.sharedui.generated.resources.import_file_subtitle
import kvn.sharedui.generated.resources.invalid_share_link
import kvn.sharedui.generated.resources.invalid_share_link_reason
import kvn.sharedui.generated.resources.manual_entry
import kvn.sharedui.generated.resources.manual_entry_subtitle
import kvn.sharedui.generated.resources.paste_clipboard
import kvn.sharedui.generated.resources.paste_clipboard_subtitle
import kvn.sharedui.generated.resources.qr_scan_cancelled
import kvn.sharedui.generated.resources.save
import kvn.sharedui.generated.resources.scan_qr_code
import kvn.sharedui.generated.resources.scan_qr_subtitle
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource
import kotlin.time.Duration.Companion.milliseconds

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

    val invalidLinkMessage = stringResource(Res.string.invalid_share_link)
    val emptyClipboardMessage = stringResource(Res.string.clipboard_empty)
    val qrCancelledMessage = stringResource(Res.string.qr_scan_cancelled)
    val alreadyAddedMessage = stringResource(Res.string.config_already_added)
    val unreadableFileMessage = stringResource(Res.string.config_file_unreadable)
    val severalServersMessage = stringResource(Res.string.config_file_several_servers)

    // Suspending — paste/QR onClick already runs inside a coroutine, so we can
    // call this directly without a nested launch (which previously left the
    // duplicate-message coroutine racing the outer one).
    suspend fun importFromUrl(
        url: String,
        fallbackName: String? = null,
    ) {
        // A picked file can arrive in a process Android just restored, before
        // the saved configs have loaded; adding one then would not be saved,
        // and the load would replace it.
        viewModel.isLoaded.first { it }
        when (val result = viewModel.importShareLink(url, fallbackName)) {
            ImportResult.Added -> onBack()
            is ImportResult.InvalidUrl ->
                // The parser knows which line it choked on; "couldn't parse this"
                // alone leaves a one-typo `.conf` with nothing to act on.
                snackbarHostState.showSnackbar(
                    result.reason
                        ?.let { getString(Res.string.invalid_share_link_reason, it) }
                        ?: invalidLinkMessage,
                )
            ImportResult.Duplicate ->
                snackbarHostState.showSnackbar(alreadyAddedMessage)
        }
    }

    val filePicker =
        rememberConfigFilePicker { picked ->
            importPickedFile(
                picked = picked,
                refuse = { snackbarHostState.showSnackbar(it) },
                unreadableMessage = unreadableFileMessage,
                severalServersMessage = severalServersMessage,
                import = ::importFromUrl,
            )
        }

    // The action cards cascade in on entry; this is how many have been revealed.
    var revealedCards by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        repeat(ACTION_CARD_COUNT) { index ->
            revealedCards = index + 1
            delay(CARD_STAGGER)
        }
    }

    Scaffold(
        topBar = {
            BackTopBar(title = stringResource(Res.string.add_server), onBack = onBack)
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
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

                // Paste from clipboard
                StaggeredCard(visible = revealedCards > 0) {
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
                    StaggeredCard(visible = revealedCards > 1) {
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

                // Import from a file — only where the platform has a picker
                if (filePicker != null) {
                    StaggeredCard(visible = revealedCards > 2) {
                        ActionCard(
                            icon = vectorResource(Res.drawable.ic_description),
                            title = stringResource(Res.string.import_file),
                            subtitle = stringResource(Res.string.import_file_subtitle),
                            onClick = filePicker::pick,
                        )
                    }
                }

                // Manual entry
                StaggeredCard(visible = revealedCards > 3) {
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
                            coroutineScope.launch {
                                if (viewModel.addConfig(config)) {
                                    onBack()
                                } else {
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
}

/**
 * Hands a picked file's text to [import], named after the file. A file that
 * could not be read, holds nothing, or holds several links is [refuse]d with
 * the matching message — one server per file until subscriptions exist. A
 * cancelled pick does nothing.
 */
private suspend fun importPickedFile(
    picked: PickedFile,
    refuse: suspend (message: String) -> Unit,
    unreadableMessage: String,
    severalServersMessage: String,
    import: suspend (text: String, fileName: String?) -> Unit,
) {
    when (picked) {
        PickedFile.Cancelled -> Unit
        PickedFile.Unreadable -> refuse(unreadableMessage)
        is PickedFile.Picked ->
            when {
                picked.text.isBlank() -> refuse(unreadableMessage)
                holdsSeveralServers(picked.text) -> refuse(severalServersMessage)
                else -> import(picked.text, picked.name)
            }
    }
}

/**
 * Wraps an action card in the shared cascade-in animation. The cards had
 * the same seven-line AnimatedVisibility each.
 */
@Composable
private fun StaggeredCard(
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter =
            slideInVertically(
                spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
            ) { it / 3 } + fadeIn(),
    ) {
        content()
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
                tint = AppTheme.brand.accent,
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

/** Paste, scan, file and manual entry. */
private const val ACTION_CARD_COUNT = 4

private val CARD_STAGGER = 80.milliseconds
