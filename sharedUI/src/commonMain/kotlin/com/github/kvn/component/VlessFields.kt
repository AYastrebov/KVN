package com.github.kvn.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.kvn.engine.XhttpTransport
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.alpn_hint
import kvn.sharedui.generated.resources.alpn_supporting
import kvn.sharedui.generated.resources.final_mask_hint
import kvn.sharedui.generated.resources.final_mask_supporting
import kvn.sharedui.generated.resources.reality_mldsa65_hint
import kvn.sharedui.generated.resources.reality_mldsa65_supporting
import kvn.sharedui.generated.resources.reality_pbk_hint
import kvn.sharedui.generated.resources.reality_required
import kvn.sharedui.generated.resources.reality_sid_hint
import kvn.sharedui.generated.resources.security_hint
import kvn.sharedui.generated.resources.vision_label
import kvn.sharedui.generated.resources.vless_advanced_title
import kvn.sharedui.generated.resources.vless_encryption_hint
import kvn.sharedui.generated.resources.vless_encryption_supporting
import kvn.sharedui.generated.resources.vless_transport_hint
import kvn.sharedui.generated.resources.xhttp_extra_hint
import kvn.sharedui.generated.resources.xhttp_extra_supporting
import kvn.sharedui.generated.resources.xhttp_host_hint
import kvn.sharedui.generated.resources.xhttp_host_supporting
import kvn.sharedui.generated.resources.xhttp_mode_hint
import kvn.sharedui.generated.resources.xhttp_path_hint
import org.jetbrains.compose.resources.stringResource

/** VLESS: how it is secured, what carries it, and a folded section for what few servers use. */
@Composable
internal fun VlessFields(state: ConfigFormState) {
    LabelledDropdown(
        label = stringResource(Res.string.security_hint),
        value = state.vlessSecurity.label,
        options = VlessSecurity.entries.map { it to it.label },
        onSelect = { state.vlessSecurity = it },
    )
    if (state.vlessSecurity == VlessSecurity.REALITY) RealityFields(state)
    if (state.vlessSecurity != VlessSecurity.NONE) SniField(state)

    LabelledDropdown(
        label = stringResource(Res.string.vless_transport_hint),
        value = state.vlessTransport.label,
        options = VlessTransport.entries.map { it to it.label },
        onSelect = { state.vlessTransport = it },
    )
    if (state.vlessTransport == VlessTransport.XHTTP) XhttpFields(state)

    if (state.toInput().visionApplies) {
        FormSwitchRow(
            label = stringResource(Res.string.vision_label),
            checked = state.vision,
            onCheckedChange = { state.vision = it },
        )
    }
    FormSection(
        title = stringResource(Res.string.vless_advanced_title),
        initiallyExpanded = state.hasAdvancedVless(),
    ) {
        AdvancedVlessFields(state)
    }
}

/** Whether the server being edited uses something the folded section holds. */
private fun ConfigFormState.hasAdvancedVless(): Boolean =
    listOf(vlessEncryption, realityMldsa65, xhttpExtra, finalMask).any { it.isNotBlank() } ||
        (alpn.isNotBlank() && toInput().alpnApplies)

@Composable
private fun RealityFields(state: ConfigFormState) {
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

@Composable
private fun XhttpFields(state: ConfigFormState) {
    FormField(
        value = state.xhttpPath,
        onValueChange = { state.xhttpPath = it },
        label = stringResource(Res.string.xhttp_path_hint),
        modifier = Modifier.fillMaxWidth(),
    )
    FormField(
        value = state.xhttpHost,
        onValueChange = { state.xhttpHost = it },
        label = stringResource(Res.string.xhttp_host_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.xhttp_host_supporting),
    )
    LabelledDropdown(
        label = stringResource(Res.string.xhttp_mode_hint),
        value = state.xhttpMode.wireName,
        options = XhttpTransport.Mode.entries.map { it to it.wireName },
        onSelect = { state.xhttpMode = it },
    )
}

@Composable
private fun AdvancedVlessFields(state: ConfigFormState) {
    val input = state.toInput()
    val invalid = input.vlessInvalidFields()
    FormField(
        value = state.vlessEncryption,
        onValueChange = { state.vlessEncryption = it },
        label = stringResource(Res.string.vless_encryption_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.vless_encryption_supporting),
        isError = VlessField.ENCRYPTION in invalid,
    )
    if (state.vlessSecurity == VlessSecurity.REALITY) {
        FormField(
            value = state.realityMldsa65,
            onValueChange = { state.realityMldsa65 = it },
            label = stringResource(Res.string.reality_mldsa65_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(Res.string.reality_mldsa65_supporting),
            isError = VlessField.MLDSA65 in invalid,
        )
    }
    if (input.alpnApplies) {
        FormField(
            value = state.alpn,
            onValueChange = { state.alpn = it },
            label = stringResource(Res.string.alpn_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(Res.string.alpn_supporting),
        )
    }
    if (state.vlessTransport == VlessTransport.XHTTP) {
        FormField(
            value = state.xhttpExtra,
            onValueChange = { state.xhttpExtra = it },
            label = stringResource(Res.string.xhttp_extra_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(Res.string.xhttp_extra_supporting),
            isError = VlessField.XHTTP_EXTRA in invalid,
        )
    }
    FormField(
        value = state.finalMask,
        onValueChange = { state.finalMask = it },
        label = stringResource(Res.string.final_mask_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.final_mask_supporting),
        isError = VlessField.FINAL_MASK in invalid,
    )
}
