package com.github.kvn.androidApp.vpn

/**
 * Decides which network callbacks reach shoes as a rebind. No Android
 * imports, so the rule is unit-tested on the JVM like [NetworkSelector].
 *
 * Registering a `NetworkCallback` makes Android replay the current state at
 * once: `onAvailable` for every matching network, then
 * `onLinkPropertiesChanged` for each. That replay describes the network the
 * tunnel was created on a few milliseconds earlier, but passed on to shoes
 * it rebinds a WireGuard-family endpoint right after the first handshake
 * initiation went out, and the reply then lands on the closed socket.
 * WireGuard retries only after its 5 s rekey timeout, so every WireGuard,
 * AmneziaWG and Phobos session sat silent for about 5.5 s after Connected
 * (`HANDSHAKE(REKEY_TIMEOUT)` in every session's log, 2026-11-03).
 *
 * So callbacks are held back while the registration [settles][settle]. A
 * change [NetworkSelector] judges real during that window is owed, not lost:
 * it is paid with one rebind when the window closes. After it, every
 * callback rebinds, undebounced, as shoes asks: the selector's choice of
 * network is not necessarily the system's default, and rebinding on any
 * callback is what keeps a mismatch between the two from leaving the tunnel
 * silent.
 *
 * A lost network is never part of the replay (registration announces what
 * exists, not what went away), so [onLost] is always owed, whether or not
 * the selector was using that network: shoes' socket follows the system's
 * default, which need not be the selector's choice.
 *
 * Callbacks come from the system's callback thread and [settle] from a
 * coroutine. A callback's classification (the selector deciding whether it
 * is a real change) runs inside the same lock as the gating, so [settle]
 * cannot fall between a held-back callback and the change it turns out to
 * be, which would leave that change neither rebound nor owed.
 */
internal class RebindGate(
    private val rebind: () -> Unit,
) {
    private var settling = true
    private var owed = false

    /**
     * Any network callback. [classify] hands it to the selector, which calls
     * [onRealChange] for a real change; both happen under this lock. Then it
     * rebinds, unless the registration is still settling.
     */
    @Synchronized
    fun onCallback(classify: () -> Unit) {
        classify()
        if (!settling) rebind()
    }

    /** A network went away: never replay, so owed while settling, and rebound after. */
    @Synchronized
    fun onLost(classify: () -> Unit) {
        onRealChange()
        onCallback(classify)
    }

    /** A change [NetworkSelector] judged real; during the settle window it is owed. */
    @Synchronized
    fun onRealChange() {
        if (settling) owed = true
    }

    /** The registration replay is over: pay what is owed, then let every callback through. */
    @Synchronized
    fun settle() {
        if (!settling) return
        settling = false
        if (owed) {
            owed = false
            rebind()
        }
    }

    /** For the next registration. */
    @Synchronized
    fun reset() {
        settling = true
        owed = false
    }
}
