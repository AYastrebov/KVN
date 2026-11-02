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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.ShadowsocksConfig
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.configOrNull
import com.github.kvn.viewmodel.removedProtocolReason
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.address_hint
import kvn.sharedui.generated.resources.cipher_hint
import kvn.sharedui.generated.resources.mieru_username_supporting
import kvn.sharedui.generated.resources.naive_username_supporting
import kvn.sharedui.generated.resources.name_hint
import kvn.sharedui.generated.resources.not_editable_body
import kvn.sharedui.generated.resources.not_editable_link_label
import kvn.sharedui.generated.resources.not_editable_title
import kvn.sharedui.generated.resources.obfs_password_hint
import kvn.sharedui.generated.resources.obfs_password_supporting
import kvn.sharedui.generated.resources.password_hint
import kvn.sharedui.generated.resources.port_hint
import kvn.sharedui.generated.resources.port_hopping_hint
import kvn.sharedui.generated.resources.port_hopping_supporting
import kvn.sharedui.generated.resources.protocol_hint
import kvn.sharedui.generated.resources.reality_pbk_hint
import kvn.sharedui.generated.resources.reality_required
import kvn.sharedui.generated.resources.reality_sid_hint
import kvn.sharedui.generated.resources.security_hint
import kvn.sharedui.generated.resources.sni_hint
import kvn.sharedui.generated.resources.sni_supporting
import kvn.sharedui.generated.resources.username_hint
import kvn.sharedui.generated.resources.uuid_hint
import kvn.sharedui.generated.resources.verify_cert_label
import kvn.sharedui.generated.resources.verify_cert_supporting
import kvn.sharedui.generated.resources.vision_label
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

/**
 * Server config form used by both Add (initial = null) and Edit (initial = existing).
 *
 * Expresses the protocols in [FormProtocol]. Handed a saved link it cannot
 * parse — a removed protocol, or corrupt text — it refuses to edit rather
 * than coercing it, and explains why. See [NotEditableCard]. Every parseable
 * config has a form.
 *
 * On save it emits a [SavedConfig] whose `shareLink` is the storage format: a
 * share link built by [FormInput.toShareLink] for the URL protocols, or the
 * `.conf` text built by [WireGuardFormInput.toConfText] for the tunnel ones.
 * Those two functions are where field loss would happen.
 */
@Composable
fun ConfigForm(
    saveLabel: String,
    onSave: (SavedConfig) -> Unit,
    modifier: Modifier = Modifier,
    initial: SavedConfig? = null,
) {
    val initialConfig = remember(initial) { initial?.configOrNull() }

    // A saved link that does not parse — a removed protocol, or corrupt text —
    // cannot be edited without rewriting it as something else.
    if (initial != null && initialConfig == null) {
        NotEditableCard(initial, modifier)
        return
    }

    val initialProtocol = remember(initialConfig) { initialConfig?.formProtocol() }

    val state =
        rememberConfigFormState(initial, initialConfig, initialProtocol ?: FormProtocol.VLESS)
    // Lives here rather than in the tunnel fields so what the user typed
    // survives switching the dropdown away and back.
    var tunnelInput by
        remember(initial) {
            mutableStateOf(
                initialConfig?.toWireGuardInput()?.copy(name = initial?.displayName.orEmpty())
                    ?: WireGuardFormInput(name = state.name),
            )
        }

    FormCard(modifier) {
        LabelledDropdown(
            label = stringResource(Res.string.protocol_hint),
            value = state.protocol.label,
            options = FormProtocol.entries.map { it to it.label },
            onSelect = state::selectProtocol,
        )
        when (state.protocol) {
            FormProtocol.VLESS, FormProtocol.HYSTERIA2, FormProtocol.SHADOWSOCKS,
            FormProtocol.NAIVEPROXY, FormProtocol.MIERU, FormProtocol.SSTP,
            FormProtocol.OPENCONNECT,
            -> {
                IdentityFields(state)
                when (state.protocol) {
                    FormProtocol.HYSTERIA2 -> Hysteria2Fields(state)
                    FormProtocol.SHADOWSOCKS -> ShadowsocksFields(state)
                    FormProtocol.NAIVEPROXY ->
                        UsernameField(state, stringResource(Res.string.naive_username_supporting))
                    FormProtocol.MIERU ->
                        UsernameField(state, stringResource(Res.string.mieru_username_supporting))
                    FormProtocol.SSTP -> SstpFields(state)
                    FormProtocol.OPENCONNECT -> OpenConnectFields(state)
                    else -> VlessFields(state)
                }
                SaveButton(saveLabel, state, initial, onSave)
            }
            // The tunnel protocols serialise to `.conf` text, not a share
            // link, so they bypass ConfigFormState entirely.
            FormProtocol.WIREGUARD, FormProtocol.AMNEZIAWG ->
                WireGuardFields(
                    // The dropdown is the one place the protocol is chosen.
                    input = tunnelInput.copy(protocol = state.protocol),
                    onInputChange = { tunnelInput = it },
                    saveLabel = saveLabel,
                    initial = initial,
                    onSave = onSave,
                )
        }
    }
}

/** Name, address, port and the protocol's primary credential. */
@Composable
private fun IdentityFields(state: ConfigFormState) {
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
        FormProtocol.HYSTERIA2, FormProtocol.NAIVEPROXY, FormProtocol.MIERU, FormProtocol.SSTP,
        FormProtocol.OPENCONNECT,
        ->
            FormField(
                value = state.password,
                onValueChange = { state.password = it },
                label = stringResource(Res.string.password_hint),
                modifier = fieldModifier,
                secret = true,
                isError =
                    when (state.protocol) {
                        FormProtocol.SSTP -> SstpField.PASSWORD in state.toInput().sstpInvalidFields()
                        FormProtocol.OPENCONNECT ->
                            OpenConnectField.PASSWORD in state.toInput().openConnectInvalidFields()
                        else -> false
                    },
            )
        FormProtocol.SHADOWSOCKS ->
            FormField(
                value = state.ssPassword,
                onValueChange = { state.ssPassword = it },
                label = stringResource(Res.string.password_hint),
                modifier = fieldModifier,
                secret = true,
            )
        FormProtocol.WIREGUARD, FormProtocol.AMNEZIAWG -> error("tunnel protocols use WireGuardFields")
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
        FormSwitchRow(
            label = stringResource(Res.string.vision_label),
            checked = state.vision,
            onCheckedChange = { state.vision = it },
        )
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
    FormField(
        value = state.portHopping,
        onValueChange = { state.portHopping = it },
        label = stringResource(Res.string.port_hopping_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.port_hopping_supporting),
    )
    // The switch shows verify (on = safe default); the model stores the
    // link's spelling, insecure.
    FormSwitchRow(
        label = stringResource(Res.string.verify_cert_label),
        checked = !state.insecure,
        onCheckedChange = { state.insecure = !it },
        supporting = stringResource(Res.string.verify_cert_supporting),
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

/**
 * The one protocol-specific field NaiveProxy and mieru have: the username.
 *
 * The supporting text differs — NaiveProxy names HTTP Basic Auth so the user
 * knows which credential pair their provider means; mieru carries the
 * clock-skew warning, its signature support question (the key derives from
 * password, username and the clock rounded to two minutes, so skew presents
 * as "unreachable").
 */
@Composable
internal fun UsernameField(
    state: ConfigFormState,
    supporting: String,
    isError: Boolean = false,
) {
    FormField(
        value = state.username,
        onValueChange = { state.username = it },
        label = stringResource(Res.string.username_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = supporting,
        isError = isError,
    )
}

@Composable
internal fun SniField(
    state: ConfigFormState,
    isError: Boolean = false,
) {
    FormField(
        value = state.sni,
        onValueChange = { state.sni = it },
        label = stringResource(Res.string.sni_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.sni_supporting),
        isError = isError,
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
        colors = ButtonDefaults.buttonColors(containerColor = AppTheme.brand.accent),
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
