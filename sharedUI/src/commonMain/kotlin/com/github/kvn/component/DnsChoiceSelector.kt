package com.github.kvn.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.theme.VpnOrange
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.dns_custom_label
import kvn.sharedui.generated.resources.dns_doh_path_hint
import kvn.sharedui.generated.resources.dns_hint
import kvn.sharedui.generated.resources.dns_ip_hint
import kvn.sharedui.generated.resources.dns_ip_supporting
import kvn.sharedui.generated.resources.dns_port_hint
import kvn.sharedui.generated.resources.dns_port_supporting
import kvn.sharedui.generated.resources.dns_tls_name_hint
import kvn.sharedui.generated.resources.dns_tls_name_supporting
import kvn.sharedui.generated.resources.dns_type_hint
import kvn.sharedui.generated.resources.doh_label
import kvn.sharedui.generated.resources.ic_check
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

@Composable
internal fun DnsChoiceSelector(
    current: DnsChoice,
    onSelect: (DnsChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    // The draft survives invalid intermediate states; `current` only moves
    // when the draft validates, so the previous choice stays active.
    var customInput by
        remember {
            mutableStateOf(
                (current as? DnsChoice.Custom)?.let { CustomDnsInput.fromCustom(it) }
                    ?: CustomDnsInput(),
            )
        }
    var customMode by remember { mutableStateOf(current is DnsChoice.Custom) }

    // External-Custom → draft only: when `current` becomes a Custom choice
    // the draft doesn't already reflect (e.g. restored from storage after
    // this composable's own state was reset), resync the draft to it. Never
    // fires the other direction — a draft that doesn't yet validate while a
    // Preset is still active is the normal mid-edit state and must not be
    // clobbered.
    LaunchedEffect(current) {
        val custom = current as? DnsChoice.Custom
        if (custom != null && custom != customInput.toCustomOrNull()) {
            customInput = CustomDnsInput.fromCustom(custom)
            customMode = true
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 12.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        DnsChoiceDropdown(
            state = DnsChoiceMenuState(current, customMode),
            expanded = expanded,
            onExpandedChange = { expanded = it },
            onSelectPreset = { provider ->
                customMode = false
                onSelect(DnsChoice.Preset(provider))
                expanded = false
            },
            onSelectCustom = {
                customMode = true
                // Apply immediately when the draft already validates
                // (re-selecting a stored custom); otherwise the previous
                // choice stays active until it does.
                customInput.toCustomOrNull()?.let(onSelect)
                expanded = false
            },
        )
        if (customMode) {
            CustomDnsFields(
                input = customInput,
                onInputChange = { next ->
                    customInput = next
                    next.toCustomOrNull()?.let(onSelect)
                },
            )
        }
    }
}

/** The dropdown's current label + whether the custom entry is the active mode. */
private data class DnsChoiceMenuState(
    val current: DnsChoice,
    val customMode: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DnsChoiceDropdown(
    state: DnsChoiceMenuState,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectPreset: (DnsProvider) -> Unit,
    onSelectCustom: () -> Unit,
) {
    val (current, customMode) = state
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = onExpandedChange,
    ) {
        OutlinedTextField(
            value =
                when {
                    customMode -> stringResource(Res.string.dns_custom_label)
                    current is DnsChoice.Preset -> current.provider.label
                    else -> stringResource(Res.string.dns_custom_label)
                },
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(Res.string.dns_hint)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            shape = RoundedCornerShape(12.dp),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
        ) {
            DnsProvider.entries.forEach { provider ->
                DnsProviderMenuItem(
                    provider = provider,
                    selected = !customMode && current == DnsChoice.Preset(provider),
                    onClick = { onSelectPreset(provider) },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.dns_custom_label)) },
                onClick = onSelectCustom,
                trailingIcon =
                    if (customMode) {
                        {
                            Icon(
                                imageVector = vectorResource(Res.drawable.ic_check),
                                contentDescription = null,
                                tint = VpnOrange,
                            )
                        }
                    } else {
                        null
                    },
            )
        }
    }
}

@Composable
private fun DnsProviderMenuItem(
    provider: DnsProvider,
    selected: Boolean,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = {
            Column {
                Text(provider.label)
                if (provider.dohUrl.isNotEmpty()) {
                    Text(
                        text = stringResource(Res.string.doh_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        onClick = onClick,
        trailingIcon =
            if (selected) {
                {
                    Icon(
                        imageVector = vectorResource(Res.drawable.ic_check),
                        contentDescription = null,
                        tint = VpnOrange,
                    )
                }
            } else {
                null
            },
    )
}

@Composable
private fun CustomDnsFields(
    input: CustomDnsInput,
    onInputChange: (CustomDnsInput) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LabelledDropdown(
            label = stringResource(Res.string.dns_type_hint),
            value = input.type.label,
            options = CustomDnsType.entries.map { it to it.label },
            onSelect = { onInputChange(input.copy(type = it)) },
        )
        FormField(
            value = input.ip,
            onValueChange = { onInputChange(input.copy(ip = it)) },
            label = stringResource(Res.string.dns_ip_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(Res.string.dns_ip_supporting),
        )
        FormField(
            value = input.port,
            onValueChange = { next -> onInputChange(input.copy(port = next.filter { it.isDigit() })) },
            label = stringResource(Res.string.dns_port_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(Res.string.dns_port_supporting, input.type.defaultPort.toString()),
        )
        if (input.type != CustomDnsType.PLAIN) {
            FormField(
                value = input.tlsName,
                onValueChange = { onInputChange(input.copy(tlsName = it)) },
                label = stringResource(Res.string.dns_tls_name_hint),
                modifier = Modifier.fillMaxWidth(),
                supporting = stringResource(Res.string.dns_tls_name_supporting),
            )
        }
        if (input.type == CustomDnsType.DOH) {
            FormField(
                value = input.dohPath,
                onValueChange = { onInputChange(input.copy(dohPath = it)) },
                label = stringResource(Res.string.dns_doh_path_hint),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
