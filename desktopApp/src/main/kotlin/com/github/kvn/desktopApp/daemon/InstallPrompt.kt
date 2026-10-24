package com.github.kvn.desktopApp.daemon

import javax.swing.JOptionPane
import javax.swing.SwingUtilities

private const val TITLE = "Install the KVN network helper"

/**
 * Deliberately does not name a platform's prompt, or promise a password. The same
 * sentence has to be true under polkit on GNOME, polkit on KDE, the macOS
 * administrator prompt, and Windows' UAC — where an administrator account is
 * asked only to confirm, not for a password.
 */
private const val MESSAGE =
    "KVN needs a small background helper to create the VPN interface and manage routes and DNS.\n\n" +
        "It is installed once, and you will be asked to approve it as an administrator."

/**
 * Whether to offer the install at startup.
 *
 * Pure so the rule is testable without a window. Three conditions, and the
 * third matters: a development run has no packaged resources and so no binary
 * to install, and offering an install that cannot succeed is worse than
 * staying quiet.
 */
fun shouldOfferInstall(
    osName: String,
    socketExists: Boolean,
    bundledBinaryPresent: Boolean,
): Boolean =
    hasDaemon(osName) &&
        !socketExists &&
        bundledBinaryPresent

/**
 * Runs [body] on the AWT event dispatch thread and waits for it.
 *
 * Both dialogs below are raised from `main()`, before Compose or AWT has
 * started anything, so the calling thread is the JVM's `main` — not the EDT.
 * Swing is single-threaded: a `JOptionPane` built and shown off the EDT is
 * undefined behaviour, and the way it fails is a dialog that never paints or
 * never returns, which is exactly the moment there is no window to explain it
 * in.
 *
 * `invokeAndWait` keeps the blocking the call sites depend on — the engine
 * choice in `main()` is made from the answer — and throws if it is already on
 * the EDT, hence the guard.
 */
internal fun onEventThread(body: () -> Unit) {
    if (SwingUtilities.isEventDispatchThread()) body() else SwingUtilities.invokeAndWait(body)
}

/** Blocks on the AWT dialog; returns whether the user agreed. */
fun askToInstall(): Boolean {
    var agreed = false
    onEventThread {
        agreed =
            JOptionPane.showConfirmDialog(
                null,
                MESSAGE,
                TITLE,
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.INFORMATION_MESSAGE,
            ) == JOptionPane.OK_OPTION
    }
    return agreed
}

/** Shows why an install did not happen, with whatever the failure carried. */
fun reportInstallFailure(reason: String) {
    onEventThread {
        JOptionPane.showMessageDialog(null, reason, TITLE, JOptionPane.WARNING_MESSAGE)
    }
}
