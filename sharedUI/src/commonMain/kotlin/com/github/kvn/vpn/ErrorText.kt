package com.github.kvn.vpn

import androidx.compose.runtime.Composable
import com.github.kvn.engine.ResolverRefusal
import com.github.kvn.engine.VpnState
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.resolver_refused_peer
import kvn.sharedui.generated.resources.resolver_refused_platform
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** The four-language resource for this refusal; the resolver is its one format argument. */
fun ResolverRefusal.resource(): StringResource =
    when (reason) {
        ResolverRefusal.Reason.PLATFORM_DROPS_IPV6 -> Res.string.resolver_refused_platform
        ResolverRefusal.Reason.PEER_HAS_NO_IPV6 -> Res.string.resolver_refused_peer
    }

/** The error as the user should read it: a refusal in their language, else the controller's reason. */
@Composable
fun VpnState.Error.localizedReason(): String = refusal?.let { stringResource(it.resource(), it.resolver) } ?: reason

/** The same, for a surface outside composition — a notification or a tray — that loads its strings once. */
suspend fun ResolverRefusal.localizedMessage(): String = getString(resource(), resolver)
