package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.VpnState

/**
 * Orders the notification posts against the foreground exit. No Android
 * imports, so the ordering is testable on the JVM; [ForegroundController] is
 * the adapter.
 *
 * - [open] starts a session and returns its number.
 * - [refresh] posts the state as an ongoing notification while its session
 *   is the open one, and drops it otherwise: after the exit, and when a
 *   later session has opened since.
 * - [close] ends the session before it waits for a post in flight, so a
 *   refresh already waiting for the lock finds it closed, then calls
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

    /** The open session's number; null after [close]. */
    @Volatile private var current: Int? = null
    private var opened = 0

    fun open(): Int {
        opened++
        current = opened
        return opened
    }

    fun refresh(
        state: VpnState,
        session: Int,
    ) {
        synchronized(lock) { if (session == current) post(state, true) }
    }

    fun close(
        finalState: VpnState,
        keepNotification: Boolean,
    ) {
        current = null
        synchronized(lock) {
            stopForeground(keepNotification)
            if (keepNotification) post(finalState, false)
        }
    }
}
