package com.github.kvn.androidApp.vpn

/**
 * Decides which network callbacks reach shoes as a rebind. Generic over the
 * network [N] and its link properties [P], with no Android imports, so the
 * rule is unit-tested on the JVM.
 *
 * Registering a `NetworkCallback` makes Android replay the current state at
 * once: `onAvailable` for every matching network, then
 * `onLinkPropertiesChanged` for each. That replay describes the networks the
 * tunnel was created on a few milliseconds earlier, but passed on to shoes
 * it rebinds a WireGuard-family endpoint right after the first handshake
 * initiation went out, and the reply then lands on the closed socket.
 * WireGuard retries only after its 5 s rekey timeout, so every WireGuard,
 * AmneziaWG and Phobos session sat silent for about 5.5 s after Connected
 * (`HANDSHAKE(REKEY_TIMEOUT)` in every session's log, 2026-11-03).
 *
 * So for [the settle window][settle] after registration, a callback is held
 * back when it only repeats the [snapshot][reset] taken just before
 * registering: a network that was already there announced as available, or
 * link properties equal to the ones it had. Anything else is a real change
 * and is owed, paid with one rebind when the window closes: a network the
 * snapshot did not have, link properties that differ, and any loss. This is
 * judged against what existed, not against `NetworkSelector`'s choice of
 * network, which need not be the system default shoes' socket follows: a
 * change on what the selector treats as a backup can be the default's.
 * After the window every callback rebinds, undebounced, as before.
 *
 * Callbacks come from the system's callback thread and [settle] from a
 * coroutine; every method is synchronised, and each callback is judged and
 * gated in one step, so settling cannot fall between the two.
 */
internal class RebindGate<N : Any, P : Any>(
    private val rebind: () -> Unit,
) {
    private var settling = true
    private var owed = false

    /** Each network known in this registration, with its link properties (null: not yet known). */
    private val known = mutableMapOf<N, P?>()

    /** A new registration: hold back what repeats [snapshot], the networks there just before it. */
    @Synchronized
    fun reset(snapshot: Map<N, P?>) {
        settling = true
        owed = false
        known.clear()
        known.putAll(snapshot)
    }

    @Synchronized
    fun onAvailable(network: N) {
        if (!settling) return rebind()
        if (network !in known) {
            owed = true
            known[network] = null
        }
    }

    @Synchronized
    fun onLinkChanged(
        network: N,
        props: P,
    ) {
        if (!settling) return rebind()
        if (known[network] != props) owed = true
        known[network] = props
    }

    /** A loss is never replay: registration announces what exists, not what went away. */
    @Synchronized
    fun onLost(network: N) {
        if (!settling) return rebind()
        owed = true
        known.remove(network)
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
}
