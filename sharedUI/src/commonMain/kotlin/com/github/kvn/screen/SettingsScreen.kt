package com.github.kvn.screen

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.github.kvn.component.BackTopBar
import com.github.kvn.component.DnsChoiceSelector
import com.github.kvn.layout.contentWidth
import com.github.kvn.viewmodel.VpnViewModel
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.ic_description
import kvn.sharedui.generated.resources.logs
import kvn.sharedui.generated.resources.settings
import kvn.sharedui.generated.resources.settings_dns_supporting
import kvn.sharedui.generated.resources.settings_logs_supporting
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

/**
 * App-wide settings: the DNS resolver, and the way in to the engine log.
 *
 * Both used to sit on the main screen — DNS at the bottom of the server list,
 * the log behind an icon in the corner. Neither is something you reach for
 * while connecting, and the server pane needs its height for servers.
 */
@Composable
fun SettingsScreen(
    viewModel: VpnViewModel,
    onOpenLogs: () -> Unit,
    onBack: () -> Unit,
) {
    val dnsChoice by viewModel.dnsChoice.collectAsState()

    Scaffold(
        topBar = { BackTopBar(title = stringResource(Res.string.settings), onBack = onBack) },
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
            ) {
                Spacer(Modifier.height(8.dp))

                DnsChoiceSelector(
                    current = dnsChoice,
                    onSelect = viewModel::setDnsChoice,
                )

                Supporting(stringResource(Res.string.settings_dns_supporting))

                Spacer(Modifier.height(24.dp))

                SettingsRow(
                    title = stringResource(Res.string.logs),
                    supporting = stringResource(Res.string.settings_logs_supporting),
                    onClick = onOpenLogs,
                )

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** The explanatory line under a setting. */
@Composable
private fun Supporting(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
}

/** A whole-width row that opens another screen. */
@Composable
private fun SettingsRow(
    title: String,
    supporting: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick, role = Role.Button)
                .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = vectorResource(Res.drawable.ic_description),
            // The row's own title labels it; a second reading would be noise.
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 16.dp),
        )
        Column {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = supporting,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
