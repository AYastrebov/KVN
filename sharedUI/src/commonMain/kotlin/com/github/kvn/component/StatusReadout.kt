package com.github.kvn.component

import com.github.kvn.engine.VpnState
import com.github.kvn.net.PublicIpInfo
import com.github.kvn.screen.ConnectionPhase

/**
 * Everything [StatusPane] draws about the current connection.
 *
 * [phase] is not derived from [vpnState] here even though it could be: the
 * phase is what the label and the effects key on, and keeping it a field makes
 * that dependency explicit rather than recomputed per recomposition.
 */
internal data class StatusReadout(
    val vpnState: VpnState,
    val phase: ConnectionPhase,
    val connectionSeconds: Long,
    val ipInfo: PublicIpInfo?,
    val hideAddresses: Boolean,
)
