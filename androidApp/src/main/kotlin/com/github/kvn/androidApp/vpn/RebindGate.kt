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
 * back when it only repeats the [snapshot][reset] taken before the endpoint
 * came up: a network that was already there announced as available, or
 * link properties and validation equal to the ones it had. Anything else is
 * a real change and is owed, paid with one rebind when the window closes: a
 * network the snapshot did not have, link properties that differ, a network
 * that gained or lost validation (the system default moves with it, and the
 * socket with the default), any loss, and a snapshot network the replay no
 * longer announces, gone while the endpoint was coming up, before there was
 * a callback to say so. This is
 * judged against what existed, not against `NetworkSelector`'s choice of
 * network, which need not be the system default shoes' socket follows: a
 * change on what the selector treats as a backup can be the default's.
 * After the window every availability, link-properties and loss callback
 * rebinds, undebounced, as before; validation changes then pass unseen, as
 * they always have.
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

    /** Which [reset] the window belongs to; a [settle] for an earlier one is stale. */
    private var generation = 0L

    /** Each network known in this registration, with its link properties (null: not yet known). */
    private val known = mutableMapOf<N, P?>()

    /** Whether each known network was validated. */
    private val validated = mutableMapOf<N, Boolean>()

    /** The networks the replay has announced so far. */
    private val announced = mutableSetOf<N>()

    /** A new session: hold back what repeats [snapshot], the networks there before its endpoint. */
    @Synchronized
    fun reset(snapshot: Map<N, Seen<P>>) {
        generation++
        settling = true
        owed = false
        known.clear()
        validated.clear()
        snapshot.forEach { (network, seen) ->
            known[network] = seen.props
            validated[network] = seen.validated
        }
        announced.clear()
    }

    @Synchronized
    fun onAvailable(network: N) {
        if (!settling) return rebind()
        announced += network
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

    /** Only judged in the window, where the replay must repeat the snapshot; after it, ignored as ever. */
    @Synchronized
    fun onValidation(
        network: N,
        isValidated: Boolean,
    ) {
        if (!settling) return
        if (validated[network] != isValidated) owed = true
        validated[network] = isValidated
    }

    /** A loss is never replay: registration announces what exists, not what went away. */
    @Synchronized
    fun onLost(network: N) {
        if (!settling) return rebind()
        owed = true
        known.remove(network)
        validated.remove(network)
        announced.remove(network)
    }

    /** The window now open, to hand back to [settle] when it closes. */
    @Synchronized
    fun window(): Long = generation

    /**
     * The registration replay of [window] is over: pay what is owed, then
     * let every callback through. A timer of an earlier session, cancelled
     * too late to stop it, settles nothing: its window is not this one.
     */
    @Synchronized
    fun settle(window: Long) {
        if (window != generation || !settling) return
        settling = false
        if (!announced.containsAll(known.keys)) owed = true
        if (owed) {
            owed = false
            rebind()
        }
    }
}

/** A network as the snapshot saw it: its link properties (null: not read) and whether it was validated. */
internal data class Seen<P : Any>(
    val props: P?,
    val validated: Boolean,
)
