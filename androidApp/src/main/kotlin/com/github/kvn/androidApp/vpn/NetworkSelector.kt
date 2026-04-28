package com.github.kvn.androidApp.vpn

/**
 * Pure-logic state machine for tracking which underlying network we're using.
 * No Android imports — operates on opaque IDs of type [N].
 *
 * The system fires onAvailable for every matching network at registration
 * time and onLinkPropertiesChanged once after each onAvailable. Both are
 * "initial state" announcements, not changes; this class distinguishes them
 * from real handover events so the caller doesn't restart spuriously.
 *
 * Thread-safety: not internally synchronized. Callers must serialize calls
 * (e.g., via the system's NetworkCallback dispatch which is single-threaded).
 *
 * @param onAdoptInitial fires once for the very first network we see —
 *        used for logging/baseline only, no restart.
 * @param onSwitch fires when the active network actually changes
 *        (handover, link-properties change, or recovery from no-network).
 * @param onLost fires when our active network is gone with no fallback —
 *        the caller should typically wait for the next onAvailable.
 */
internal class NetworkSelector<N : Any>(
    private val onAdoptInitial: (N) -> Unit,
    private val onSwitch: (oldId: N?, newId: N) -> Unit,
    private val onLost: () -> Unit,
) {
    private val available = mutableSetOf<N>()
    private val linkPropsSeen = mutableSetOf<N>()
    private var current: N? = null
    private var seededInitial = false

    val activeNetwork: N? get() = current

    fun onAvailable(id: N) {
        available += id
        if (current != null) return            // already routing over something; just a backup
        current = id
        if (!seededInitial) {
            seededInitial = true
            onAdoptInitial(id)
            return                              // first network seen — baseline, no switch
        }
        onSwitch(null, id)                      // recovery from a no-network state
    }

    fun onLost(id: N) {
        available -= id
        linkPropsSeen -= id
        if (id != current) return               // we weren't using it
        val fallback = available.firstOrNull()
        current = fallback
        if (fallback != null) onSwitch(id, fallback)
        else onLost()
    }

    fun onLinkChanged(id: N) {
        if (id != current) return               // not the network we care about
        if (linkPropsSeen.add(id)) return       // first link-props event = initial baseline
        onSwitch(id, id)                        // genuine change (e.g., DHCP renewal)
    }

    fun reset() {
        available.clear()
        linkPropsSeen.clear()
        current = null
        seededInitial = false
    }
}
