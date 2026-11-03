package com.github.kvn.desktopApp.tray

import com.github.kvn.desktopApp.daemon.onEventThread
import com.github.kvn.desktopApp.uninstall.UninstallChoice
import javax.swing.JCheckBox
import javax.swing.JOptionPane

data class UninstallStrings(
    val title: String,
    val body: String,
    /** Replaces [body] when no system helper is installed. */
    val bodyNoHelper: String,
    /** Prefixed to the body when a tunnel is, or may be, up and will be stopped first. */
    val disconnectFirst: String,
    val keepData: String,
    val confirm: String,
    val cancel: String,
    val done: String,
    val trashManually: String,
    /** Replaces [trashManually] when no helper was ever installed. */
    val trashManuallyNoHelper: String,
    val failed: String,
    /** Replaces [failed] when the helper was removed but the user's data was not. */
    val dataFailed: String,
)

/**
 * The questions and answers of uninstalling KVN. Swing on the
 * event thread, as [QuitPrompt] is and for its reason: the tray outlives the
 * window, so these have to work with the window hidden.
 */
object UninstallPrompt {
    private const val CONFIRM = 0

    /** The user's choice, or null for Cancel. Cancel is the default button: Uninstall ends with the app quitting. */
    fun ask(
        strings: UninstallStrings,
        tunnelUp: Boolean,
        helperInstalled: Boolean,
    ): UninstallChoice? {
        var choice: UninstallChoice? = null
        onEventThread {
            val options = arrayOf(strings.confirm, strings.cancel)
            val keep = JCheckBox(strings.keepData, true)
            val answer =
                JOptionPane.showOptionDialog(
                    null,
                    arrayOf<Any>(messageFor(strings, tunnelUp, helperInstalled), keep),
                    strings.title,
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                    null,
                    options,
                    strings.cancel,
                )
            if (answer == CONFIRM) choice = UninstallChoice(keepUserData = keep.isSelected)
        }
        return choice
    }

    internal fun messageFor(
        strings: UninstallStrings,
        tunnelUp: Boolean,
        helperInstalled: Boolean,
    ): String {
        val body = if (helperInstalled) strings.body else strings.bodyNoHelper
        return if (tunnelUp) "${strings.disconnectFirst} $body" else body
    }

    fun finished(
        strings: UninstallStrings,
        trashed: Boolean,
        helperWasInstalled: Boolean,
    ) {
        onEventThread {
            if (trashed) {
                JOptionPane.showMessageDialog(null, strings.done, strings.title, JOptionPane.INFORMATION_MESSAGE)
            } else {
                val text = if (helperWasInstalled) strings.trashManually else strings.trashManuallyNoHelper
                JOptionPane.showMessageDialog(null, text, strings.title, JOptionPane.WARNING_MESSAGE)
            }
        }
    }

    fun failed(
        strings: UninstallStrings,
        detail: String,
        helperRemoved: Boolean = false,
    ) {
        val headline = if (helperRemoved) strings.dataFailed else strings.failed
        onEventThread {
            JOptionPane.showMessageDialog(
                null,
                "$headline\n\n$detail".trim(),
                strings.title,
                JOptionPane.WARNING_MESSAGE,
            )
        }
    }
}
