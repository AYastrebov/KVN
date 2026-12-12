package com.github.kvn.deeplink

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
    val url = pendingLink?.takeIf { isLoaded } ?: return
    val dismiss = { DeepLinkHandler.consumeIfCurrent(url) }
    val result = remember(url) { runCatching { parseShareLink(url) } }
    val parsed = result.getOrNull()
    if (parsed == null) {
        val reason = result.exceptionOrNull()?.message.orEmpty()
        AlertDialog(
            onDismissRequest = dismiss,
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
                TextButton(onClick = dismiss) {
                    Text(stringResource(Res.string.ok))
                }
            },
        )
        return
    }

    val displayName = parsed.tag?.takeIf { it.isNotBlank() } ?: "${parsed.host}:${parsed.port}"
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(Res.string.deeplink_import_title)) },
        text = {
            Text(
                stringResource(
                    Res.string.deeplink_import_message,
                    displayName,
                    parsed.host,
                    parsed.port,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                val id = Uuid.random().toString()
                val candidate =
                    SavedConfig(
                        id = id,
                        displayName = displayName,
                        shareLink = url.trim(),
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
                dismiss()
                onImported()
            }) {
                Text(stringResource(Res.string.deeplink_import_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}
