package com.github.kvn.deeplink

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.github.kvn.engine.parseShareLink
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.VpnViewModel
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.cancel
import kvn.sharedui.generated.resources.deeplink_import_confirm
import kvn.sharedui.generated.resources.deeplink_import_message
import kvn.sharedui.generated.resources.deeplink_import_title
import kvn.sharedui.generated.resources.invalid_share_link
import kvn.sharedui.generated.resources.invalid_share_link_reason
import kvn.sharedui.generated.resources.ok
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** Pending deeplink waiting for user confirmation. Display fields parsed up front, URL kept verbatim for persistence. */
private data class PendingImport(
    val displayName: String,
    val host: String,
    val port: Int,
    val url: String,
)

/**
 * Watches [DeepLinkHandler.pending], parses incoming share URLs, and prompts the
 * user before adding/selecting the resulting config. Renders nothing until a
 * deeplink arrives and the persisted snapshot has loaded.
 */
@OptIn(ExperimentalUuidApi::class)
@Composable
fun DeepLinkImportDialog(
    viewModel: VpnViewModel,
    onImported: () -> Unit,
) {
    val pendingLink by DeepLinkHandler.pending.collectAsState()
    val isLoaded by viewModel.isLoaded.collectAsState()
    var pendingImport by remember { mutableStateOf<PendingImport?>(null) }

    // Why a tapped link could not be imported -- a removed protocol (vmess,
    // trojan) or a malformed link. Said, rather than opening the app to nothing.
    var failure by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pendingLink, isLoaded) {
        // Wait until the persisted snapshot has loaded — otherwise the async load
        // in VpnViewModel.init will clobber the deeplink-added config when it lands.
        if (!isLoaded) return@LaunchedEffect
        val url = pendingLink ?: return@LaunchedEffect
        DeepLinkHandler.consume()
        // The newest link replaces whatever the last one left open: a failed
        // parse must not leave an older server's prompt up, nor a good one an
        // older error.
        pendingImport = null
        failure = null
        val parsed =
            runCatching { parseShareLink(url) }
                .onFailure { failure = it.message.orEmpty() }
                .getOrNull() ?: return@LaunchedEffect
        pendingImport =
            PendingImport(
                displayName =
                    parsed.tag?.takeIf { it.isNotBlank() }
                        ?: "${parsed.host}:${parsed.port}",
                host = parsed.host,
                port = parsed.port,
                url = url.trim(),
            )
    }

    failure?.let { reason ->
        AlertDialog(
            onDismissRequest = { failure = null },
            title = { Text(stringResource(Res.string.deeplink_import_title)) },
            text = {
                Text(
                    if (reason.isBlank()) {
                        stringResource(Res.string.invalid_share_link)
                    } else {
                        stringResource(Res.string.invalid_share_link_reason, reason)
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { failure = null }) {
                    Text(stringResource(Res.string.ok))
                }
            },
        )
    }

    pendingImport?.let { import ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text(stringResource(Res.string.deeplink_import_title)) },
            text = {
                Text(
                    stringResource(
                        Res.string.deeplink_import_message,
                        import.displayName,
                        import.host,
                        import.port,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = Uuid.random().toString()
                    val candidate =
                        SavedConfig(
                            id = id,
                            displayName = import.displayName,
                            shareLink = import.url,
                        )
                    // If this server is already saved, jump to the existing entry
                    // instead of stacking a duplicate.
                    val targetId =
                        if (viewModel.addConfig(candidate)) {
                            id
                        } else {
                            viewModel.findSameServer(candidate)?.id ?: id
                        }
                    // selectConfig handles the live-tunnel case (surfaces the
                    // existing "Switch to X?" snackbar) — addConfig only auto-
                    // selects when no config was previously selected.
                    viewModel.selectConfig(targetId)
                    pendingImport = null
                    onImported()
                }) {
                    Text(stringResource(Res.string.deeplink_import_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingImport = null }) {
                    Text(stringResource(Res.string.cancel))
                }
            },
        )
    }
}
