package com.github.kvn.desktopApp.tray

import com.github.kvn.desktopApp.daemon.onEventThread
import javax.swing.JOptionPane

data class UninstallStrings(
    val title: String,
    /** No tunnel is up. */
    val body: String,
    /** A tunnel is, or may be, up and will be stopped first. */
    val bodyConnected: String,
    val confirm: String,
    val cancel: String,
    val done: String,
    val failed: String,
)

/**
 * The questions and answers of removing the system helper. Swing on the
 * event thread, as [QuitPrompt] is and for its reason: the tray outlives the
 * window, so these have to work with the window hidden.
 */
object UninstallPrompt {
    private const val CONFIRM = 0

    /** Whether to go ahead; Cancel is the default button, since this ends with the app quitting. */
    fun ask(
        strings: UninstallStrings,
        tunnelUp: Boolean,
    ): Boolean {
        var confirmed = false
        onEventThread {
            val options = arrayOf(strings.confirm, strings.cancel)
            confirmed =
                JOptionPane.showOptionDialog(
                    null,
                    if (tunnelUp) strings.bodyConnected else strings.body,
                    strings.title,
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                    null,
                    options,
                    strings.cancel,
                ) == CONFIRM
        }
        return confirmed
    }

    fun removed(strings: UninstallStrings) {
        onEventThread {
            JOptionPane.showMessageDialog(null, strings.done, strings.title, JOptionPane.INFORMATION_MESSAGE)
        }
    }

    fun failed(
        strings: UninstallStrings,
        detail: String,
    ) {
        onEventThread {
            JOptionPane.showMessageDialog(
                null,
                "${strings.failed}\n\n$detail".trim(),
                strings.title,
                JOptionPane.WARNING_MESSAGE,
            )
        }
    }
}
