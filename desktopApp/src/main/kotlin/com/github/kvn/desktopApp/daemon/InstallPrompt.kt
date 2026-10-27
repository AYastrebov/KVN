package com.github.kvn.desktopApp.daemon

import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.helper_update_body
import kvn.sharedui.generated.resources.helper_update_body_connected
import kvn.sharedui.generated.resources.helper_update_failed
import kvn.sharedui.generated.resources.helper_update_later
import kvn.sharedui.generated.resources.helper_update_not_running
import kvn.sharedui.generated.resources.helper_update_now
import kvn.sharedui.generated.resources.helper_update_title
import org.jetbrains.compose.resources.getString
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

/** The update question's words, resolved once at startup from the shared four-locale resources. */
internal data class HelperUpdateStrings(
    val title: String,
    /** `%1$s` installed, `%2$s` bundled. */
    val body: String,
    /** The same, saying the running tunnel will drop. */
    val bodyConnected: String,
    val updateNow: String,
    val later: String,
    val failed: String,
    val notRunning: String,
)

@Suppress("RedundantSuspendModifier") // false positive: getString suspends; the rule does not credit it
internal suspend fun loadHelperUpdateStrings(): HelperUpdateStrings =
    HelperUpdateStrings(
        title = getString(Res.string.helper_update_title),
        body = getString(Res.string.helper_update_body),
        bodyConnected = getString(Res.string.helper_update_body_connected),
        updateNow = getString(Res.string.helper_update_now),
        later = getString(Res.string.helper_update_later),
        failed = getString(Res.string.helper_update_failed),
        notRunning = getString(Res.string.helper_update_not_running),
    )

/**
 * Asks whether to update the installed daemon to the bundled one; true to
 * update. "Later" is the default button: an update restarts the daemon, and
 * a stray Enter must not drop a running tunnel.
 */
internal fun askToUpdate(
    strings: HelperUpdateStrings,
    running: RunningDaemon,
    bundledVersion: String,
): Boolean {
    var agreed = false
    onEventThread {
        val body = if (running.sessionRunning) strings.bodyConnected else strings.body
        val options = arrayOf(strings.updateNow, strings.later)
        agreed =
            JOptionPane.showOptionDialog(
                null,
                body.format(running.version, bundledVersion),
                strings.title,
                JOptionPane.YES_NO_OPTION,
                if (running.sessionRunning) JOptionPane.WARNING_MESSAGE else JOptionPane.INFORMATION_MESSAGE,
                null,
                options,
                strings.later,
            ) == 0
    }
    return agreed
}

/** Shows a daemon problem under [title], on the event thread. */
internal fun reportHelperProblem(
    title: String,
    message: String,
) {
    onEventThread {
        JOptionPane.showMessageDialog(null, message, title, JOptionPane.WARNING_MESSAGE)
    }
}
