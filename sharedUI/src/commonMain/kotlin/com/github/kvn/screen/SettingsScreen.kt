package com.github.kvn.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.github.kvn.clipboard.writePlainText
import com.github.kvn.component.BackTopBar
import com.github.kvn.component.DnsChoiceSelector
import com.github.kvn.layout.contentWidth
import com.github.kvn.platform.appVersionName
import com.github.kvn.platform.platformName
import com.github.kvn.theme.AppTheme
import com.github.kvn.theme.ThemeMode
import com.github.kvn.viewmodel.VpnViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.ic_description
import kvn.sharedui.generated.resources.logs
import kvn.sharedui.generated.resources.settings
import kvn.sharedui.generated.resources.settings_app_version
import kvn.sharedui.generated.resources.settings_copy_diagnostics
import kvn.sharedui.generated.resources.settings_diagnostics_copied
import kvn.sharedui.generated.resources.settings_dns_supporting
import kvn.sharedui.generated.resources.settings_hide_addresses
import kvn.sharedui.generated.resources.settings_hide_addresses_supporting
import kvn.sharedui.generated.resources.settings_logs_supporting
import kvn.sharedui.generated.resources.settings_platform
import kvn.sharedui.generated.resources.settings_probe_latency
import kvn.sharedui.generated.resources.settings_probe_latency_supporting
import kvn.sharedui.generated.resources.settings_section_about
import kvn.sharedui.generated.resources.settings_section_appearance
import kvn.sharedui.generated.resources.settings_section_network
import kvn.sharedui.generated.resources.settings_section_privacy
import kvn.sharedui.generated.resources.settings_theme
import kvn.sharedui.generated.resources.settings_theme_dark
import kvn.sharedui.generated.resources.settings_theme_light
import kvn.sharedui.generated.resources.settings_theme_system
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

/** The gap between one section's last row and the next section's heading. */
private val SECTION_GAP = 28.dp

/**
 * App-wide settings, grouped: how it looks, what it shows, what it touches on
 * the network, and what to quote in a bug report.
 *
 * DNS and the log both used to sit on the main screen — DNS at the bottom of
 * the server list, the log behind a corner icon. Neither is something you reach
 * for while connecting, and the server pane needs its height for servers.
 */
@Composable
fun SettingsScreen(
    viewModel: VpnViewModel,
    onOpenLogs: () -> Unit,
    onBack: () -> Unit,
) {
    val dnsChoice by viewModel.dnsChoice.collectAsState()
    val themeMode by viewModel.themeMode.collectAsState()
    val hideAddresses by viewModel.hideAddresses.collectAsState()
    val probeLatency by viewModel.probeLatency.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }

    Scaffold(
        topBar = { BackTopBar(title = stringResource(Res.string.settings), onBack = onBack) },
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
            ) {
                SectionHeading(stringResource(Res.string.settings_section_appearance), first = true)
                ThemePicker(current = themeMode, onSelect = viewModel::setThemeMode)

                SectionHeading(stringResource(Res.string.settings_section_privacy))
                SwitchRow(
                    title = stringResource(Res.string.settings_hide_addresses),
                    supporting = stringResource(Res.string.settings_hide_addresses_supporting),
                    checked = hideAddresses,
                    // The panel header's eye button drives the same persisted
                    // setting; this is a second way in, not a second state.
                    onCheckedChange = { viewModel.toggleHideAddresses() },
                )

                SectionHeading(stringResource(Res.string.settings_section_network))
                DnsChoiceSelector(current = dnsChoice, onSelect = viewModel::setDnsChoice)
                Supporting(stringResource(Res.string.settings_dns_supporting))
                Spacer(Modifier.height(16.dp))
                SwitchRow(
                    title = stringResource(Res.string.settings_probe_latency),
                    supporting = stringResource(Res.string.settings_probe_latency_supporting),
                    checked = probeLatency,
                    onCheckedChange = viewModel::setProbeLatency,
                )

                SectionHeading(stringResource(Res.string.settings_section_about))
                AboutSection(onOpenLogs = onOpenLogs, snackbarHostState = snackbarHostState)

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** App version, platform, the way in to the log, and one tap to quote them all. */
@Composable
private fun AboutSection(
    onOpenLogs: () -> Unit,
    snackbarHostState: SnackbarHostState,
) {
    val version = appVersionName()
    val platform = platformName()
    val versionLabel = stringResource(Res.string.settings_app_version)
    val platformLabel = stringResource(Res.string.settings_platform)
    val copiedMessage = stringResource(Res.string.settings_diagnostics_copied)
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copyJob by remember { mutableStateOf<Job?>(null) }

    ValueRow(label = versionLabel, value = version)
    ValueRow(label = platformLabel, value = platform)

    NavigationRow(
        title = stringResource(Res.string.logs),
        supporting = stringResource(Res.string.settings_logs_supporting),
        onClick = onOpenLogs,
    )

    TextButton(
        onClick = {
            // One job, cancelled on re-tap: showSnackbar serialises on a mutex,
            // so five taps would otherwise queue five four-second messages.
            copyJob?.cancel()
            copyJob =
                scope.launch {
                    // Versions only. A server's share link is a credential and
                    // the exit IP is the thing this app exists to protect, so
                    // neither goes near a bug report, however convenient.
                    //
                    // The keys are fixed English, not the localized labels: this
                    // is pasted into a bug report, and a maintainer should not
                    // have to recognise "Версия приложения" to read it.
                    clipboard.writePlainText("App version: $version\nPlatform: $platform")
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(copiedMessage)
                }
        },
        colors = ButtonDefaults.textButtonColors(contentColor = AppTheme.brand.accent),
        modifier = Modifier.padding(top = 8.dp),
    ) {
        Text(stringResource(Res.string.settings_copy_diagnostics))
    }
}

/** System / Light / Dark, as three chips rather than a menu — there are only three. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThemePicker(
    current: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
) {
    Text(
        text = stringResource(Res.string.settings_theme),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    // FlowRow, not Row: three chips of Russian ("Системная / Светлая / Тёмная")
    // overflow a 360 dp phone somewhere past font scale 1.4, and an unweighted
    // last chip gets only the leftover width — at 2.0 that is a glyph per line.
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemeMode.entries.forEach { mode ->
            val label =
                when (mode) {
                    ThemeMode.System -> stringResource(Res.string.settings_theme_system)
                    ThemeMode.Light -> stringResource(Res.string.settings_theme_light)
                    ThemeMode.Dark -> stringResource(Res.string.settings_theme_dark)
                }
            FilterChip(
                selected = mode == current,
                onClick = { onSelect(mode) },
                label = { Text(label) },
                // The scheme's primary is the generated blue; every other
                // selected control in the app is the brand orange.
                colors =
                    FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AppTheme.brand.selectedRow,
                        selectedLabelColor = AppTheme.brand.accent,
                    ),
                border =
                    FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = mode == current,
                        selectedBorderColor = AppTheme.brand.accent,
                        // Material's own selected width is 0.dp, so without
                        // this the accent border above never draws at all.
                        selectedBorderWidth = 1.dp,
                    ),
            )
        }
    }
}

/** A heading over a group of related settings. */
@Composable
private fun SectionHeading(
    text: String,
    first: Boolean = false,
) {
    Spacer(Modifier.height(if (first) 16.dp else SECTION_GAP))
    Text(
        // Cased in the resources, like active_node. uppercase() here would use
        // the default locale's rules — Turkish would turn "i" into "İ" — and
        // would take the choice away from whoever writes the translation.
        text = text,
        style = AppTheme.type.eyebrow,
        color = AppTheme.brand.accent,
        modifier = Modifier.padding(bottom = 12.dp),
    )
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

/**
 * A setting that is on or off. The whole row toggles, not just the switch.
 *
 * `toggleable`, not `clickable(role = Role.Switch)`: the role alone names the
 * control without carrying its state, so a screen reader read the row as a
 * button and never said whether the setting was on or off. Toggleable puts the
 * value in the semantics tree and offers the toggle action.
 */
@Composable
private fun SwitchRow(
    title: String,
    supporting: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Supporting(supporting)
        }
        // Null so the row owns the click: a switch with its own handler is a
        // second tap target saying the same thing, and reads twice to TalkBack.
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors =
                SwitchDefaults.colors(
                    checkedTrackColor = AppTheme.brand.accent,
                    checkedBorderColor = AppTheme.brand.accent,
                    // White rather than the scheme's onPrimary, which is a dark
                    // navy: the accent is a saturated orange in both palettes,
                    // so the thumb has to clear it in both.
                    checkedThumbColor = Color.White,
                ),
        )
    }
}

/** A read-only fact: label on the left, value on the right. */
@Composable
private fun ValueRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f).padding(end = 16.dp),
        )
        Text(
            text = value,
            style = AppTheme.type.readoutSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A whole-width row that opens another screen. */
@Composable
private fun NavigationRow(
    title: String,
    supporting: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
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
            Supporting(supporting)
        }
    }
}
