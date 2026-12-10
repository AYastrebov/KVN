package com.github.kvn.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.kvn.engine.HomeNetwork
import com.github.kvn.engine.percentEncode
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.home_network_accepted
import kvn.sharedui.generated.resources.home_network_add
import kvn.sharedui.generated.resources.home_network_hint
import kvn.sharedui.generated.resources.home_network_label
import kvn.sharedui.generated.resources.home_network_not_a_subnet
import kvn.sharedui.generated.resources.home_network_not_private
import kvn.sharedui.generated.resources.home_network_overlap
import kvn.sharedui.generated.resources.home_network_remove
import kvn.sharedui.generated.resources.home_network_supporting
import kvn.sharedui.generated.resources.home_network_too_many
import kvn.sharedui.generated.resources.home_network_too_wide
import kvn.sharedui.generated.resources.home_network_tunnel_overlap
import kvn.sharedui.generated.resources.ic_add
import kvn.sharedui.generated.resources.ic_close
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

/*
 * The home networks on the SSTP and OpenConnect forms: a switch and, while it
 * is on, one field per subnet, up to HomeNetwork.MAX. See HomeNetwork and
 * docs/superpowers/specs/2026-11-03-home-network-access-design.md.
 */

/**
 * What [HomeNetwork] refuses in each field while the switch is on, in field
 * order: null for a blank field or a valid one. A field that overlaps one
 * above it is refused for that, so the user is pointed at the later of the
 * two. All null while the switch is off.
 */
internal fun FormInput.homeNetworkRefusals(): List<HomeNetwork.Refusal?> {
    val above = mutableListOf<HomeNetwork>()
    return homeNetworks.map { text ->
        when {
            !homeNetworkOn || text.isBlank() -> null
            else ->
                HomeNetwork.refusalOf(text) ?: HomeNetwork.parse(text).let { network ->
                    if (above.any(network::overlaps)) HomeNetwork.Refusal.OVERLAP else null.also { above += network }
                }
        }
    }
}

/** On, and a field holds something [HomeNetwork] refuses: the field is marked and Save held. */
internal fun FormInput.homeNetworkInvalid(): Boolean = homeNetworkRefusals().any { it != null }

/** The four-language wording of a refusal, shown under the field so the user can correct it. */
internal fun HomeNetwork.Refusal.resource(): StringResource =
    when (this) {
        HomeNetwork.Refusal.NOT_A_SUBNET -> Res.string.home_network_not_a_subnet
        HomeNetwork.Refusal.NOT_PRIVATE -> Res.string.home_network_not_private
        HomeNetwork.Refusal.TOO_WIDE -> Res.string.home_network_too_wide
        HomeNetwork.Refusal.TUNNEL_OVERLAP -> Res.string.home_network_tunnel_overlap
        HomeNetwork.Refusal.OVERLAP -> Res.string.home_network_overlap
        HomeNetwork.Refusal.TOO_MANY -> Res.string.home_network_too_many
    }

/** On with a field left empty: Save is held but the field is not marked, as for any required field. */
internal fun FormInput.homeNetworkMissing(): Boolean = homeNetworkOn && homeNetworks.any(String::isBlank)

/**
 * The `home=` parameter for KVN's SSTP and OpenConnect links: the subnets
 * normalised (`192.168.1.1/24` is written as `192.168.1.0/24`) and joined by
 * commas; null when the switch is off, whatever the fields still hold, or
 * when a value or the list is refused.
 */
internal fun FormInput.homeNetworkParam(): Pair<String, String>? {
    val networks = homeNetworks.map { HomeNetwork.parseOrNull(it) ?: return null }
    return if (!homeNetworkOn || HomeNetwork.listRefusalOf(networks) != null) {
        null
    } else {
        "home" to percentEncode(networks.joinToString(","))
    }
}

/**
 * The switch and, while it is on, a field per subnet. Each field's supporting
 * line names the rule a refused value breaks, or else says what is accepted,
 * so a red field is never left unexplained. A field can be removed while
 * there is more than one, and one added until there are [HomeNetwork.MAX].
 */
@Composable
internal fun HomeNetworkFields(state: ConfigFormState) {
    val refusals = state.toInput().homeNetworkRefusals()
    FormSwitchRow(
        label = stringResource(Res.string.home_network_label),
        checked = state.homeNetworkOn,
        onCheckedChange = state::switchHomeNetwork,
        supporting = stringResource(Res.string.home_network_supporting),
    )
    if (!state.homeNetworkOn) return
    state.homeNetworks.forEachIndexed { index, value ->
        val refusal = refusals.getOrNull(index)
        val label = stringResource(Res.string.home_network_hint)
        // An empty field is named by its place, so its remove button never reads "Remove subnet ".
        val name = value.trim().ifEmpty { "${index + 1}" }
        FormField(
            value = value,
            onValueChange = { state.homeNetworks[index] = it },
            label = label,
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(refusal?.resource() ?: Res.string.home_network_accepted),
            isError = refusal != null,
            trailing =
                if (state.homeNetworks.size > 1) {
                    {
                        IconButton(onClick = { state.removeHomeNetwork(index) }) {
                            Icon(
                                imageVector = vectorResource(Res.drawable.ic_close),
                                contentDescription = stringResource(Res.string.home_network_remove, name),
                            )
                        }
                    }
                } else {
                    null
                },
        )
    }
    if (state.canAddHomeNetwork) {
        TextButton(onClick = state::addHomeNetwork) {
            Icon(imageVector = vectorResource(Res.drawable.ic_add), contentDescription = null)
            Text(stringResource(Res.string.home_network_add))
        }
    }
}
