package com.github.kvn.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.kvn.engine.HomeNetwork
import com.github.kvn.engine.percentEncode
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.home_network_accepted
import kvn.sharedui.generated.resources.home_network_hint
import kvn.sharedui.generated.resources.home_network_label
import kvn.sharedui.generated.resources.home_network_not_a_subnet
import kvn.sharedui.generated.resources.home_network_not_private
import kvn.sharedui.generated.resources.home_network_supporting
import kvn.sharedui.generated.resources.home_network_too_wide
import kvn.sharedui.generated.resources.home_network_tunnel_overlap
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/*
 * The home network on the SSTP and OpenConnect forms: a switch, and the
 * subnet field while it is on. See HomeNetwork and
 * docs/superpowers/specs/2026-11-03-home-network-access-design.md.
 */

/** What [HomeNetwork] refuses in the field while the switch is on; null when off, blank or valid. */
internal fun FormInput.homeNetworkRefusal(): HomeNetwork.Refusal? =
    if (homeNetworkOn && homeNetwork.isNotBlank()) HomeNetwork.refusalOf(homeNetwork) else null

/** On, and holding something [HomeNetwork] refuses: the field is marked and Save held. */
internal fun FormInput.homeNetworkInvalid(): Boolean = homeNetworkRefusal() != null

/** The four-language wording of a refusal, shown under the field so the user can correct it. */
internal fun HomeNetwork.Refusal.resource(): StringResource =
    when (this) {
        HomeNetwork.Refusal.NOT_A_SUBNET -> Res.string.home_network_not_a_subnet
        HomeNetwork.Refusal.NOT_PRIVATE -> Res.string.home_network_not_private
        HomeNetwork.Refusal.TOO_WIDE -> Res.string.home_network_too_wide
        HomeNetwork.Refusal.TUNNEL_OVERLAP -> Res.string.home_network_tunnel_overlap
    }

/** On with nothing typed: Save is held but the field is not marked, as for any required field. */
internal fun FormInput.homeNetworkMissing(): Boolean = homeNetworkOn && homeNetwork.isBlank()

/**
 * The `home=` parameter for KVN's SSTP and OpenConnect links, normalised
 * (`192.168.1.1/24` is written as `192.168.1.0/24`); null when the switch is
 * off, whatever the field still holds, or when the value does not parse.
 */
internal fun FormInput.homeNetworkParam(): Pair<String, String>? =
    if (homeNetworkOn) HomeNetwork.parseOrNull(homeNetwork)?.let { "home" to percentEncode(it.toString()) } else null

/**
 * The switch and, while it is on, the subnet field. The field's supporting
 * line names the rule a refused value breaks, or else says what is accepted,
 * so a red field is never left unexplained.
 */
@Composable
internal fun HomeNetworkFields(state: ConfigFormState) {
    val refusal = state.toInput().homeNetworkRefusal()
    FormSwitchRow(
        label = stringResource(Res.string.home_network_label),
        checked = state.homeNetworkOn,
        onCheckedChange = state::switchHomeNetwork,
        supporting = stringResource(Res.string.home_network_supporting),
    )
    if (state.homeNetworkOn) {
        FormField(
            value = state.homeNetwork,
            onValueChange = { state.homeNetwork = it },
            label = stringResource(Res.string.home_network_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(refusal?.resource() ?: Res.string.home_network_accepted),
            isError = refusal != null,
        )
    }
}
