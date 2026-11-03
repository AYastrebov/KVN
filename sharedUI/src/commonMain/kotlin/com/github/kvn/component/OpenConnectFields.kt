package com.github.kvn.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.camouflage_hint
import kvn.sharedui.generated.resources.cert_pin_hint
import kvn.sharedui.generated.resources.cert_pin_supporting
import kvn.sharedui.generated.resources.openconnect_camouflage_supporting
import kvn.sharedui.generated.resources.openconnect_group_hint
import kvn.sharedui.generated.resources.openconnect_group_supporting
import kvn.sharedui.generated.resources.openconnect_path_hint
import kvn.sharedui.generated.resources.openconnect_path_supporting
import kvn.sharedui.generated.resources.openconnect_username_supporting
import org.jetbrains.compose.resources.stringResource

/**
 * OpenConnect: SSTP's account, certificate and camouflage fields, without
 * PAP, and with the group and the login path. As for SSTP there is no switch
 * to turn verification off: a pin is the only way past a certificate that
 * does not verify.
 */
@Composable
internal fun OpenConnectFields(state: ConfigFormState) {
    val invalid = state.toInput().openConnectInvalidFields()
    UsernameField(
        state,
        stringResource(Res.string.openconnect_username_supporting),
        isError = OpenConnectField.USERNAME in invalid,
    )
    FormField(
        value = state.ocGroup,
        onValueChange = { state.ocGroup = it },
        label = stringResource(Res.string.openconnect_group_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.openconnect_group_supporting),
        isError = OpenConnectField.GROUP in invalid,
    )
    SniField(state, isError = OpenConnectField.SNI in invalid)
    FormField(
        value = state.certificatePin,
        onValueChange = { state.certificatePin = it },
        label = stringResource(Res.string.cert_pin_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.cert_pin_supporting),
        isError = OpenConnectField.PIN in invalid,
    )
    FormField(
        value = state.camouflageSecret,
        onValueChange = { state.camouflageSecret = it },
        label = stringResource(Res.string.camouflage_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.openconnect_camouflage_supporting),
        secret = true,
        isError = OpenConnectField.SECRET in invalid,
    )
    FormField(
        value = state.ocPath,
        onValueChange = { state.ocPath = it },
        label = stringResource(Res.string.openconnect_path_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.openconnect_path_supporting),
        isError = OpenConnectField.PATH in invalid,
    )
    HomeNetworkFields(state, isError = OpenConnectField.HOME_NETWORK in invalid)
}
