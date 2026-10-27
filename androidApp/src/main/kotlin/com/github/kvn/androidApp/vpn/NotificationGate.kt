package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.VpnState

/**
 * Orders the notification posts against the foreground exit. No Android
 * imports, so the ordering is testable on the JVM; [ForegroundController] is
 * the adapter.
 *
 * - [refresh] posts the state as an ongoing notification while the gate is
 *   open, and drops it otherwise.
 * - [close] waits for a post in flight, shuts the gate, and calls
 *   [stopForeground]. When the notification is kept (Error), it then posts
 *   [close]'s final state itself, dismissible: no refresh can be relied on
 *   to carry the reason, because the session ends in the same main-thread
 *   step that publishes it.
 *
 * The refresh posts come from an IO thread and the exit runs on the main
 * thread; a post that finished after the removal used to leave an ongoing
 * notification with no service behind it.
 */
internal class NotificationGate(
    private val post: (state: VpnState, ongoing: Boolean) -> Unit,
    private val stopForeground: (keepNotification: Boolean) -> Unit,
) {
    private val lock = Any()
    private var open = false

    fun open() {
        synchronized(lock) { open = true }
    }

    fun refresh(state: VpnState) {
        synchronized(lock) { if (open) post(state, true) }
    }

    fun close(
        finalState: VpnState,
        keepNotification: Boolean,
    ) {
        synchronized(lock) {
            open = false
            stopForeground(keepNotification)
            if (keepNotification) post(finalState, false)
        }
    }
}
