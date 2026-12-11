package com.github.kvn.vpn

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.flow.Flow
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

    /**
     * A stop the engine answered without confirming it released the tunnel
     * device — shoes' `StopOutcome::TimedOut`. The host's routes and DNS
     * were still put back, so Disconnected is the truth for traffic; the
     * device is what is unconfirmed, and the next start finishes the
     * cleanup before it applies anything. Said rather than swallowed, so a
     * connection that then misbehaves has its explanation on screen and in
     * the log.
     */
    data object DeviceReleaseUnconfirmed : VpnWarning()
}

/**
 * Platform-specific VPN tunnel controller.
 *
 * Android wires this through to `KVNVpnService` over `startService` intents,
 * observing `VpnStateHolder` (the same state the service writes to). iOS runs a
 * real Network Extension tunnel. Desktop is the shared `TunnelController`
 * over a `TunnelEngine` — the privileged daemon, or one that refuses when
 * there is none — which Android and iOS move onto in turn.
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
     *
     * A `Flow` rather than a `SharedFlow`, so an implementation may hold a
     * warning until a screen takes it: the one that shows these leaves
     * composition whenever Settings or Logs is open, and a hot flow with no
     * subscriber drops what it is given.
     */
    val warnings: Flow<VpnWarning>

    /** Start (or re-start) the tunnel using the given VLESS URL. */
    fun start(
        shareLink: String,
        dns: DnsChoice = DnsChoice.Default,
    )

    /** Tear the tunnel down. Idempotent. */
    fun stop()
}
