package com.github.kvn.component

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.PhobosObfuscation
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.SavedConfig
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.address_hint
import kvn.sharedui.generated.resources.name_hint
import kvn.sharedui.generated.resources.port_hint
import kvn.sharedui.generated.resources.wg_allowed_ips_hint
import kvn.sharedui.generated.resources.wg_content_padding_hint
import kvn.sharedui.generated.resources.wg_disable_cookies_label
import kvn.sharedui.generated.resources.wg_header_protection_hint
import kvn.sharedui.generated.resources.wg_keepalive_hint
import kvn.sharedui.generated.resources.wg_keepalive_supporting
import kvn.sharedui.generated.resources.wg_keepalive_timeout_hint
import kvn.sharedui.generated.resources.wg_max_handshake_attempts_hint
import kvn.sharedui.generated.resources.wg_mtu_hint
import kvn.sharedui.generated.resources.wg_peer_public_key_hint
import kvn.sharedui.generated.resources.wg_phobos_key_hint
import kvn.sharedui.generated.resources.wg_phobos_key_supporting
import kvn.sharedui.generated.resources.wg_phobos_masking_auto
import kvn.sharedui.generated.resources.wg_phobos_masking_hint
import kvn.sharedui.generated.resources.wg_phobos_masking_none
import kvn.sharedui.generated.resources.wg_phobos_max_dummy_hint
import kvn.sharedui.generated.resources.wg_phobos_media_clock_hint
import kvn.sharedui.generated.resources.wg_phobos_media_pt_hint
import kvn.sharedui.generated.resources.wg_phobos_media_ssrc_hint
import kvn.sharedui.generated.resources.wg_phobos_obfuscate_bytes_hint
import kvn.sharedui.generated.resources.wg_preshared_key_hint
import kvn.sharedui.generated.resources.wg_private_key_hint
import kvn.sharedui.generated.resources.wg_random_trailers_label
import kvn.sharedui.generated.resources.wg_reject_after_time_hint
import kvn.sharedui.generated.resources.wg_rekey_after_time_hint
import kvn.sharedui.generated.resources.wg_rekey_timeout_hint
import kvn.sharedui.generated.resources.wg_section_awg20
import kvn.sharedui.generated.resources.wg_section_awg30
import kvn.sharedui.generated.resources.wg_section_awg31
import kvn.sharedui.generated.resources.wg_section_keys
import kvn.sharedui.generated.resources.wg_section_phobos
import kvn.sharedui.generated.resources.wg_tunnel_address_hint
import kvn.sharedui.generated.resources.wg_tunnel_address_supporting
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

/**
 * Fields for the two tunnel protocols, rendered by [ConfigForm] in place of
 * the share-link fields when WireGuard or AmneziaWG is selected.
 *
 * Separate from `ConfigForm.kt` because these serialise to `.conf` text rather
 * than a URL, and because 35 fields would not fit alongside the URL protocols
 * in one composable. The input lives in the caller so it survives switching
 * the protocol dropdown away and back.
 *
 * The protocol dropdown picks the sections: WireGuard shows the Phobos one,
 * AmneziaWG its 2.0, 3.0 and 3.1 ones. There is no AmneziaWG version
 * selector: a config *is* 3.1 because it sets those keys, and with every
 * AmneziaWG section empty it saves as plain WireGuard. See
 * [WireGuardFormInput.toConfText].
 */
@Composable
internal fun ColumnScope.WireGuardFields(
    input: WireGuardFormInput,
    onInputChange: (WireGuardFormInput) -> Unit,
    saveLabel: String,
    initial: SavedConfig?,
    onSave: (SavedConfig) -> Unit,
) {
    val errors = input.validate()

    IdentityFields(input, onInputChange, errors)
    KeysAndPeerSection(input, onInputChange, errors)
    if (input.protocol == FormProtocol.WIREGUARD) {
        PhobosSection(input, onInputChange, errors)
    } else {
        Awg20Section(input, onInputChange, errors)
        Awg30Section(input, onInputChange, errors)
        Awg31Section(input, onInputChange)
    }
    OuterServerSection(input, onInputChange)

    Button(
        onClick = {
            onSave(
                SavedConfig(
                    id = initial?.id ?: Uuid.random().toString(),
                    displayName = input.name.trim(),
                    shareLink = input.toConfText(),
                ),
            )
        },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = AppTheme.brand.accent),
        enabled = errors.isEmpty(),
    ) {
        Text(saveLabel, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 4.dp))
    }
}

/**
 * Name and the *server* endpoint. The label is the same "Server address" the
 * URL protocols use, deliberately distinct from the tunnel address below —
 * a `.conf` calls the server `Endpoint` and the local IP `Address`, and a
 * user who swaps them gets a config that parses and cannot connect.
 */
@Composable
private fun IdentityFields(
    input: WireGuardFormInput,
    onChange: (WireGuardFormInput) -> Unit,
    errors: Map<WgField, String>,
) {
    FormField(
        value = input.name,
        onValueChange = { onChange(input.copy(name = it)) },
        label = stringResource(Res.string.name_hint),
        modifier = Modifier.fillMaxWidth(),
    )
    FormField(
        value = input.serverAddress,
        onValueChange = { onChange(input.copy(serverAddress = it)) },
        label = stringResource(Res.string.address_hint),
        modifier = Modifier.fillMaxWidth(),
    )
    FormField(
        value = input.port,
        onValueChange = { onChange(input.copy(port = it.filter(Char::isDigit))) },
        label = stringResource(Res.string.port_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = errors[WgField.PORT],
    )
}

@Composable
private fun KeysAndPeerSection(
    input: WireGuardFormInput,
    onChange: (WireGuardFormInput) -> Unit,
    errors: Map<WgField, String>,
) {
    FormSection(stringResource(Res.string.wg_section_keys), initiallyExpanded = true) {
        FormField(
            value = input.privateKey,
            onValueChange = { onChange(input.copy(privateKey = it)) },
            label = stringResource(Res.string.wg_private_key_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = errors[WgField.PRIVATE_KEY],
            secret = true,
        )
        FormField(
            value = input.peerPublicKey,
            onValueChange = { onChange(input.copy(peerPublicKey = it)) },
            label = stringResource(Res.string.wg_peer_public_key_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = errors[WgField.PEER_PUBLIC_KEY],
        )
        FormField(
            value = input.presharedKey,
            onValueChange = { onChange(input.copy(presharedKey = it)) },
            label = stringResource(Res.string.wg_preshared_key_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = errors[WgField.PRESHARED_KEY],
            secret = true,
        )
        FormField(
            value = input.tunnelAddress,
            onValueChange = { onChange(input.copy(tunnelAddress = it)) },
            label = stringResource(Res.string.wg_tunnel_address_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = errors[WgField.TUNNEL_ADDRESS] ?: stringResource(Res.string.wg_tunnel_address_supporting),
        )
        FormField(
            value = input.allowedIps,
            onValueChange = { onChange(input.copy(allowedIps = it)) },
            label = stringResource(Res.string.wg_allowed_ips_hint),
            modifier = Modifier.fillMaxWidth(),
        )
        FormField(
            value = input.mtu,
            onValueChange = { onChange(input.copy(mtu = it)) },
            label = stringResource(Res.string.wg_mtu_hint),
            modifier = Modifier.fillMaxWidth(),
            // The fragmentation warning is not an error and does not block Save;
            // it defers to one when the box does not hold a number at all.
            supporting = errors[WgField.MTU] ?: input.fragmentationHint(),
        )
        FormField(
            value = input.keepalive,
            onValueChange = { onChange(input.copy(keepalive = it)) },
            label = stringResource(Res.string.wg_keepalive_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = errors[WgField.KEEPALIVE] ?: stringResource(Res.string.wg_keepalive_supporting),
        )
    }
}

/** `Jc`–`H4` are `.conf` key names, not prose, so they are not resources. */
@Composable
private fun Awg20Section(
    input: WireGuardFormInput,
    onChange: (WireGuardFormInput) -> Unit,
    errors: Map<WgField, String>,
) {
    FormSection(stringResource(Res.string.wg_section_awg20), initiallyExpanded = input.hasAwg20()) {
        AwgFields(
            input = input,
            onChange = onChange,
            errors = errors,
            fields =
                listOf(
                    "Jc" to WgField.JC,
                    "Jmin" to WgField.JMIN,
                    "Jmax" to WgField.JMAX,
                    "S1" to WgField.S1,
                    "S2" to WgField.S2,
                    "S3" to WgField.S3,
                    "S4" to WgField.S4,
                    "H1" to WgField.H1,
                    "H2" to WgField.H2,
                    "H3" to WgField.H3,
                    "H4" to WgField.H4,
                ),
        )
    }
}

@Composable
private fun Awg30Section(
    input: WireGuardFormInput,
    onChange: (WireGuardFormInput) -> Unit,
    errors: Map<WgField, String>,
) {
    FormSection(stringResource(Res.string.wg_section_awg30), initiallyExpanded = input.hasAwg30()) {
        AwgFields(
            input = input,
            onChange = onChange,
            errors = errors,
            fields =
                listOf(
                    "I1" to WgField.I1,
                    "I2" to WgField.I2,
                    "I3" to WgField.I3,
                    "I4" to WgField.I4,
                    "I5" to WgField.I5,
                    stringResource(Res.string.wg_header_protection_hint) to WgField.HEADER_PROTECTION_KEY,
                    stringResource(Res.string.wg_content_padding_hint) to WgField.CONTENT_PADDING_ADDITION,
                    stringResource(Res.string.wg_rekey_after_time_hint) to WgField.REKEY_AFTER_TIME,
                    stringResource(Res.string.wg_rekey_timeout_hint) to WgField.REKEY_TIMEOUT,
                    stringResource(Res.string.wg_reject_after_time_hint) to WgField.REJECT_AFTER_TIME,
                    stringResource(Res.string.wg_keepalive_timeout_hint) to WgField.KEEPALIVE_TIMEOUT,
                    stringResource(Res.string.wg_max_handshake_attempts_hint) to WgField.MAX_HANDSHAKE_ATTEMPTS,
                ),
        )
    }
}

@Composable
private fun Awg31Section(
    input: WireGuardFormInput,
    onChange: (WireGuardFormInput) -> Unit,
) {
    FormSection(
        stringResource(Res.string.wg_section_awg31),
        initiallyExpanded = input.randomTrailers || input.disableCookies,
    ) {
        FormSwitchRow(
            label = stringResource(Res.string.wg_random_trailers_label),
            checked = input.randomTrailers,
            onCheckedChange = { onChange(input.copy(randomTrailers = it)) },
        )
        FormSwitchRow(
            label = stringResource(Res.string.wg_disable_cookies_label),
            checked = input.disableCookies,
            onCheckedChange = { onChange(input.copy(disableCookies = it)) },
        )
    }
}

@Composable
private fun AwgFields(
    input: WireGuardFormInput,
    onChange: (WireGuardFormInput) -> Unit,
    errors: Map<WgField, String>,
    fields: List<Pair<String, WgField>>,
) {
    fields.forEach { (label, field) ->
        FormField(
            value = input.awgField(field),
            onValueChange = { onChange(input.setAwgField(field, it)) },
            label = label,
            modifier = Modifier.fillMaxWidth(),
            supporting = errors[field],
        )
    }
}

/**
 * A Phobos server's obfuscation, one preset's `[instance]` values. The RTP
 * fields show only under MEDIA masking, the one they shape. The server
 * address above is then the preset's obfuscator port, which is what a
 * Phobos `.conf` names as `target`.
 */
@Composable
private fun PhobosSection(
    input: WireGuardFormInput,
    onChange: (WireGuardFormInput) -> Unit,
    errors: Map<WgField, String>,
) {
    FormSection(stringResource(Res.string.wg_section_phobos), initiallyExpanded = input.hasPhobos()) {
        FormField(
            value = input.phobosKey,
            onValueChange = { onChange(input.copy(phobosKey = it)) },
            label = stringResource(Res.string.wg_phobos_key_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = errors[WgField.PHOBOS_KEY] ?: stringResource(Res.string.wg_phobos_key_supporting),
            secret = true,
        )
        val maskings =
            listOf(
                PhobosObfuscation.Masking.AUTO to stringResource(Res.string.wg_phobos_masking_auto),
                PhobosObfuscation.Masking.NONE to stringResource(Res.string.wg_phobos_masking_none),
                // Protocol names, not prose.
                PhobosObfuscation.Masking.STUN to "STUN",
                PhobosObfuscation.Masking.MEDIA to "MEDIA (RTP)",
            )
        LabelledDropdown(
            label = stringResource(Res.string.wg_phobos_masking_hint),
            value = maskings.first { it.first == input.phobosMasking }.second,
            options = maskings,
            onSelect = { onChange(input.copy(phobosMasking = it)) },
        )
        val labels =
            mapOf(
                WgField.PHOBOS_MAX_DUMMY to stringResource(Res.string.wg_phobos_max_dummy_hint),
                WgField.PHOBOS_OBFUSCATE_BYTES to stringResource(Res.string.wg_phobos_obfuscate_bytes_hint),
                WgField.PHOBOS_MEDIA_PT to stringResource(Res.string.wg_phobos_media_pt_hint),
                WgField.PHOBOS_MEDIA_SSRC to stringResource(Res.string.wg_phobos_media_ssrc_hint),
                WgField.PHOBOS_MEDIA_CLOCK to stringResource(Res.string.wg_phobos_media_clock_hint),
            )
        // The same list validation reads, so a hidden field never holds Save.
        val numbers = input.activePhobosNumbers().map { (field, _) -> labels.getValue(field) to field }
        numbers.forEach { (label, field) ->
            FormField(
                value = input.awgField(field),
                onValueChange = { value -> onChange(input.setAwgField(field, value.filter(Char::isDigit))) },
                label = label,
                modifier = Modifier.fillMaxWidth(),
                supporting = errors[field],
            )
        }
    }
}
