package com.github.kvn.vpn

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Non-fatal warnings emitted by a [VpnController]. Carries identity only —
 * the UI is responsible for resolving each variant to a localized string.
 */
sealed class VpnWarning {
    /**
     * The user denied the runtime `POST_NOTIFICATIONS` permission on Android
     * 13+. The VPN service still runs, but the foreground-service
     * notification is suppressed by the system, hiding state, the Disconnect
     * action, and any Error reason from outside the app.
     */
    data object NotificationPermissionDenied : VpnWarning()
}

/**
 * Platform-specific VPN tunnel controller.
 *
 * Android wires this through to `KVNVpnService` over `startService` intents,
 * observing `VpnStateHolder` (the same state the service writes to). iOS runs a
 * real Network Extension tunnel. Desktop runs the real share-link → YAML →
 * files pipeline behind a `DesktopEngine` seam — simulated only at that seam,
 * until a real subprocess/extension engine lands there.
 *
 * The Compose-scoped prepare-consent / notification-permission launchers are
 * the responsibility of the platform's controller-construction site, not of
 * this interface — see `rememberAndroidVpnController` on Android.
 */
interface VpnController {
    val state: StateFlow<VpnState>

    /**
     * Non-fatal warnings meant for transient UI display (Snackbar). Carries
     * identity only — the UI translates each variant to a localized string.
     * Platforms with nothing to warn about expose a never-emitting flow.
     */
    val warnings: SharedFlow<VpnWarning>

    /** Start (or re-start) the tunnel using the given VLESS URL. */
    fun start(
        shareLink: String,
        dns: DnsChoice = DnsChoice.Default,
    )

    /** Tear the tunnel down. Idempotent. */
    fun stop()
}
