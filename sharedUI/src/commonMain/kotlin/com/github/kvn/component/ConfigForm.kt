package com.github.kvn.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.ShadowsocksConfig
import com.github.kvn.theme.VpnOrange
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.configOrNull
import com.github.kvn.viewmodel.removedProtocolReason
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.address_hint
import kvn.sharedui.generated.resources.cipher_hint
import kvn.sharedui.generated.resources.name_hint
import kvn.sharedui.generated.resources.not_editable_body
import kvn.sharedui.generated.resources.not_editable_link_label
import kvn.sharedui.generated.resources.not_editable_title
import kvn.sharedui.generated.resources.obfs_password_hint
import kvn.sharedui.generated.resources.obfs_password_supporting
import kvn.sharedui.generated.resources.password_hint
import kvn.sharedui.generated.resources.port_hint
import kvn.sharedui.generated.resources.protocol_hint
import kvn.sharedui.generated.resources.reality_pbk_hint
import kvn.sharedui.generated.resources.reality_required
import kvn.sharedui.generated.resources.reality_sid_hint
import kvn.sharedui.generated.resources.security_hint
import kvn.sharedui.generated.resources.sni_hint
import kvn.sharedui.generated.resources.sni_supporting
import kvn.sharedui.generated.resources.uuid_hint
import kvn.sharedui.generated.resources.vision_label
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

/**
 * Server config form used by both Add (initial = null) and Edit (initial = existing).
 *
 * Expresses the protocols in [FormProtocol]. Handed a saved config it cannot
 * represent — an AmneziaWG `.conf`, a NaiveProxy link, or a link for a protocol
 * KVN has dropped — it refuses to edit rather than coercing it, and explains
 * why. See [NotEditableCard].
 *
 * On save it builds the share link and emits a [SavedConfig]; the link is the
 * storage format, so [FormInput.toShareLink] is where field loss would happen.
 */
@Composable
fun ConfigForm(
    saveLabel: String,
    onSave: (SavedConfig) -> Unit,
    modifier: Modifier = Modifier,
    initial: SavedConfig? = null,
) {
    val initialConfig = remember(initial) { initial?.configOrNull() }
    val initialProtocol = remember(initialConfig) { initialConfig?.formProtocolOrNull() }

    // Editing something the form cannot express would rewrite it on save.
    if (initial != null && initialProtocol == null) {
        NotEditableCard(initial, modifier)
        return
    }

    val state =
        rememberConfigFormState(initial, initialConfig, initialProtocol ?: FormProtocol.VLESS)

    FormCard(modifier) {
        IdentityFields(state)
        when (state.protocol) {
            FormProtocol.VLESS -> VlessFields(state)
            FormProtocol.HYSTERIA2 -> Hysteria2Fields(state)
            FormProtocol.SHADOWSOCKS -> ShadowsocksFields(state)
        }
        SaveButton(saveLabel, state, initial, onSave)
    }
}

/** Protocol, name, address, port and the protocol's primary credential. */
@Composable
private fun IdentityFields(state: ConfigFormState) {
    LabelledDropdown(
        label = stringResource(Res.string.protocol_hint),
        value = state.protocol.label,
        options = FormProtocol.entries.map { it to it.label },
        onSelect = state::selectProtocol,
    )
    FormField(
        value = state.name,
        onValueChange = { state.name = it },
        label = stringResource(Res.string.name_hint),
        modifier = Modifier.fillMaxWidth(),
    )
    FormField(
        value = state.address,
        onValueChange = { state.address = it },
        label = stringResource(Res.string.address_hint),
        modifier = Modifier.fillMaxWidth(),
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = state.port,
            onValueChange = { state.port = it.filter { c -> c.isDigit() } },
            label = { Text(stringResource(Res.string.port_hint)) },
            singleLine = true,
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        CredentialField(state)
    }
}

@Composable
private fun RowScope.CredentialField(state: ConfigFormState) {
    val fieldModifier = Modifier.weight(2f)
    when (state.protocol) {
        FormProtocol.VLESS ->
            FormField(
                value = state.uuid,
                onValueChange = { state.uuid = it },
                label = stringResource(Res.string.uuid_hint),
                modifier = fieldModifier,
            )
        FormProtocol.HYSTERIA2 ->
            FormField(
                value = state.password,
                onValueChange = { state.password = it },
                label = stringResource(Res.string.password_hint),
                modifier = fieldModifier,
                secret = true,
            )
        FormProtocol.SHADOWSOCKS ->
            FormField(
                value = state.ssPassword,
                onValueChange = { state.ssPassword = it },
                label = stringResource(Res.string.password_hint),
                modifier = fieldModifier,
                secret = true,
            )
    }
}

@Composable
private fun VlessFields(state: ConfigFormState) {
    LabelledDropdown(
        label = stringResource(Res.string.security_hint),
        value = state.vlessSecurity.label,
        options = VlessSecurity.entries.map { it to it.label },
        onSelect = { state.vlessSecurity = it },
    )

    if (state.vlessSecurity == VlessSecurity.REALITY) {
        val required = stringResource(Res.string.reality_required)
        FormField(
            value = state.realityPublicKey,
            onValueChange = { state.realityPublicKey = it },
            label = stringResource(Res.string.reality_pbk_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = required,
        )
        FormField(
            value = state.realityShortId,
            onValueChange = { state.realityShortId = it },
            label = stringResource(Res.string.reality_sid_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = required,
        )
    }

    if (state.vlessSecurity != VlessSecurity.NONE) {
        SniField(state)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(Res.string.vision_label),
                style = MaterialTheme.typography.bodyMedium,
            )
            Switch(checked = state.vision, onCheckedChange = { state.vision = it })
        }
    }
}

@Composable
private fun Hysteria2Fields(state: ConfigFormState) {
    SniField(state)
    FormField(
        value = state.obfsPassword,
        onValueChange = { state.obfsPassword = it },
        label = stringResource(Res.string.obfs_password_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.obfs_password_supporting),
        secret = true,
    )
}

@Composable
private fun ShadowsocksFields(state: ConfigFormState) {
    LabelledDropdown(
        label = stringResource(Res.string.cipher_hint),
        value = state.ssMethod,
        options = ShadowsocksConfig.SUPPORTED_CIPHERS.map { it to it },
        onSelect = { state.ssMethod = it },
    )
}

@Composable
private fun SniField(state: ConfigFormState) {
    FormField(
        value = state.sni,
        onValueChange = { state.sni = it },
        label = stringResource(Res.string.sni_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.sni_supporting),
    )
}

@Composable
private fun SaveButton(
    label: String,
    state: ConfigFormState,
    initial: SavedConfig?,
    onSave: (SavedConfig) -> Unit,
) {
    val input = state.toInput()
    Button(
        onClick = {
            onSave(
                SavedConfig(
                    id = initial?.id ?: Uuid.random().toString(),
                    displayName = state.name.trim(),
                    shareLink = input.toShareLink(),
                ),
            )
        },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = VpnOrange),
        enabled = input.isComplete(),
    ) {
        Text(
            text = label,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(vertical = 4.dp),
        )
    }
}

/**
 * Shown instead of the form for a saved config the form cannot represent.
 *
 * Editing it would mean rewriting it as whichever protocol the form defaults
 * to, so the link is shown read-only with the reason it is not editable.
 */
@Composable
private fun NotEditableCard(
    config: SavedConfig,
    modifier: Modifier = Modifier,
) {
    FormCard(modifier) {
        Text(
            text = stringResource(Res.string.not_editable_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = config.removedProtocolReason() ?: stringResource(Res.string.not_editable_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FormField(
            value = config.shareLink,
            onValueChange = {},
            label = stringResource(Res.string.not_editable_link_label),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
