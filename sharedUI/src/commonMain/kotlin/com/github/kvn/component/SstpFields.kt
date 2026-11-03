package com.github.kvn.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.camouflage_hint
import kvn.sharedui.generated.resources.camouflage_supporting
import kvn.sharedui.generated.resources.cert_pin_hint
import kvn.sharedui.generated.resources.cert_pin_supporting
import kvn.sharedui.generated.resources.pap_label
import kvn.sharedui.generated.resources.pap_supporting
import kvn.sharedui.generated.resources.sstp_username_supporting
import org.jetbrains.compose.resources.stringResource

/**
 * SSTP: the account, the certificate's name or pin, Keenetic's camouflage
 * secret, and PAP. There is no switch to turn verification off: a pin is
 * the only way past a certificate that does not verify, since shoes
 * refuses `verify: false` without one.
 *
 * A field holding something shoes would refuse is marked, and its
 * supporting line says what it takes; Save stays off until it parses.
 */
@Composable
internal fun SstpFields(state: ConfigFormState) {
    val invalid = state.toInput().sstpInvalidFields()
    UsernameField(
        state,
        stringResource(Res.string.sstp_username_supporting),
        isError = SstpField.USERNAME in invalid,
    )
    SniField(state, isError = SstpField.SNI in invalid)
    FormField(
        value = state.certificatePin,
        onValueChange = { state.certificatePin = it },
        label = stringResource(Res.string.cert_pin_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.cert_pin_supporting),
        isError = SstpField.PIN in invalid,
    )
    FormField(
        value = state.camouflageSecret,
        onValueChange = { state.camouflageSecret = it },
        label = stringResource(Res.string.camouflage_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.camouflage_supporting),
        secret = true,
        isError = SstpField.SECRET in invalid,
    )
    FormSwitchRow(
        label = stringResource(Res.string.pap_label),
        checked = state.allowPap,
        onCheckedChange = { state.allowPap = it },
        supporting = stringResource(Res.string.pap_supporting),
    )
    HomeNetworkFields(state, isError = SstpField.HOME_NETWORK in invalid)
}
