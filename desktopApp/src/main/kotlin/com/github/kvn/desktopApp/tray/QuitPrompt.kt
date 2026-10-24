package com.github.kvn.desktopApp.tray

import com.github.kvn.desktopApp.daemon.onEventThread
import javax.swing.JOptionPane

enum class QuitChoice { DISCONNECT_AND_QUIT, KEEP_TUNNEL, CANCEL }

data class QuitStrings(
    val title: String,
    /** The tunnel is up. */
    val body: String,
    /** The tunnel may be up: a stop failed or is still in flight. */
    val bodyUncertain: String,
    val disconnectAndQuit: String,
    val keepTunnel: String,
    val cancel: String,
)

/**
 * The question Quit asks while a tunnel is up. The daemon keeps the session
 * after the app is gone, and with the app goes the only icon that showed it,
 * so leaving is a choice the user has to make rather than a default.
 *
 * A Swing dialog on the event thread, as the install prompt is: it has to
 * work with the window hidden, which rules out a Compose dialog inside it.
 */
object QuitPrompt {
    private const val DISCONNECT = 0
    private const val KEEP = 1

    fun ask(
        strings: QuitStrings,
        confirmedLive: Boolean,
    ): QuitChoice {
        var choice = QuitChoice.CANCEL
        onEventThread {
            val options = arrayOf(strings.disconnectAndQuit, strings.keepTunnel, strings.cancel)
            val picked =
                JOptionPane.showOptionDialog(
                    null,
                    if (confirmedLive) strings.body else strings.bodyUncertain,
                    strings.title,
                    JOptionPane.YES_NO_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                    null,
                    options,
                    strings.cancel,
                )
            choice =
                when (picked) {
                    DISCONNECT -> QuitChoice.DISCONNECT_AND_QUIT
                    KEEP -> QuitChoice.KEEP_TUNNEL
                    else -> QuitChoice.CANCEL
                }
        }
        return choice
    }
}
