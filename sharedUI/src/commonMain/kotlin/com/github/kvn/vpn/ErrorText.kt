package com.github.kvn.vpn

import androidx.compose.runtime.Composable
import com.github.kvn.engine.ResolverRefusal
import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.VpnState
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.helper_outdated
import kvn.sharedui.generated.resources.resolver_refused_peer
import kvn.sharedui.generated.resources.resolver_refused_platform
import kvn.sharedui.generated.resources.start_failure_helper_lost
import kvn.sharedui.generated.resources.start_failure_no_helper
import kvn.sharedui.generated.resources.start_failure_no_server
import kvn.sharedui.generated.resources.start_failure_no_vpn_consent
import kvn.sharedui.generated.resources.start_failure_vpn_consent_denied
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** The four-language resource for this refusal; the resolver is its one format argument. */
fun ResolverRefusal.resource(): StringResource =
    when (reason) {
        ResolverRefusal.Reason.PLATFORM_DROPS_IPV6 -> Res.string.resolver_refused_platform
        ResolverRefusal.Reason.PEER_HAS_NO_IPV6 -> Res.string.resolver_refused_peer
    }

/** The four-language resource for this start failure. */
fun StartFailure.resource(): StringResource =
    when (this) {
        StartFailure.NO_SERVER -> Res.string.start_failure_no_server
        StartFailure.NO_VPN_CONSENT -> Res.string.start_failure_no_vpn_consent
        StartFailure.VPN_CONSENT_DENIED -> Res.string.start_failure_vpn_consent_denied
        StartFailure.NO_HELPER -> Res.string.start_failure_no_helper
        StartFailure.HELPER_LOST -> Res.string.start_failure_helper_lost
    }

/** The error as the user should read it: a refusal or a start failure in their language, else the reason. */
@Composable
fun VpnState.Error.localizedReason(): String =
    refusal?.let { stringResource(it.resource(), it.resolver) }
        ?: startFailure?.let { stringResource(it.resource()) }
        ?: outdatedHelper?.let { stringResource(Res.string.helper_outdated, it.engineVersion, it.minimum) }
        ?: reason

/** The same, for a surface outside composition — a notification or a tray — that loads its strings once. */
suspend fun ResolverRefusal.localizedMessage(): String = getString(resource(), resolver)
