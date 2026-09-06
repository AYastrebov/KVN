package com.github.kvn.desktopApp.daemon

import javax.swing.JOptionPane

private const val TITLE = "Install the KVN network helper"

/**
 * Deliberately does not name a platform's password dialog. The same sentence
 * has to be true under polkit on GNOME, polkit on KDE, and the macOS
 * administrator prompt.
 */
private const val MESSAGE =
    "KVN needs a small background helper to create the VPN interface and manage routes and DNS.\n\n" +
        "It is installed once, and you will be asked for your administrator password."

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
    (osName.startsWith("Mac") || osName.startsWith("Linux")) &&
        !socketExists &&
        bundledBinaryPresent

/** Blocks on the AWT dialog; returns whether the user agreed. */
fun askToInstall(): Boolean =
    JOptionPane.showConfirmDialog(
        null,
        MESSAGE,
        TITLE,
        JOptionPane.OK_CANCEL_OPTION,
        JOptionPane.INFORMATION_MESSAGE,
    ) == JOptionPane.OK_OPTION

/** Shows why an install did not happen, with whatever the failure carried. */
fun reportInstallFailure(reason: String) {
    JOptionPane.showMessageDialog(null, reason, TITLE, JOptionPane.WARNING_MESSAGE)
}
