package com.github.kvn.desktopApp.tray

import com.github.kvn.engine.VpnState
import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.dnsChoice
import com.github.kvn.viewmodel.selectedConfig
import com.github.kvn.vpn.VpnController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long Disconnect-and-quit waits for the engine before leaving anyway. */
private const val QUIT_STOP_TIMEOUT_MS = 10_000L

/**
 * Ties the VPN controller's state to whatever shows it, and owns what the
 * indicator can do: open the window, connect the selected server, disconnect,
 * quit. Platform-free — both renderers collect [state] and call [onAction].
 *
 * Close hides the window when an indicator is live and quits when none is,
 * because a hidden window with no icon is an app the user cannot find.
 * Quit while a tunnel is up asks ([quitPrompt]); the daemon keeps the session
 * after the app is gone, and with the app goes the only icon that showed it.
 *
 * Connect reads the persisted snapshot rather than the view model — the
 * view model lives inside the window's composition and the tray outlives
 * the window — and the view model follows the same controller state, so the
 * two agree without talking.
 */
class IndicatorController(
    private val vpn: VpnController,
    private val configStore: ConfigStore,
    private val notifier: Notifier,
    private val kind: IndicatorKind,
    words: TrayStrings,
    private val scope: CoroutineScope,
) {
    private val strings = words.indicator
    private val announcements = words.announcements
    private val _state = MutableStateFlow(indicatorStateFor(vpn.state.value, null, strings))
    val state: StateFlow<IndicatorState> = _state.asStateFlow()

    val windowVisible = MutableStateFlow(true)

    /** Bumped on every Open, so a window that is already visible still comes to the front. */
    val openRequests = MutableStateFlow(0)

    /** Set by the composition root to `exitApplication`; a no-op until there is one. */
    @Volatile
    var exit: () -> Unit = {}

    /** Asks the user what Quit should do with a live tunnel. Cancel until something real is installed. */
    @Volatile
    var quitPrompt: () -> QuitChoice = { QuitChoice.CANCEL }

    @Volatile
    private var serverLabel: String? = null

    init {
        // UNDISPATCHED so the first state is reflected before the constructor
        // returns and a renderer built right after sees the real icon.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { follow() }
    }

    private suspend fun follow() {
        var previous: VpnState? = null
        vpn.state.collect { current ->
            if (current is VpnState.Connecting || (current is VpnState.Connected && previous !is VpnState.Connected)) {
                serverLabel = selectedLabel()
            }
            _state.value = indicatorStateFor(current, serverLabel, strings)
            announcementFor(previous, current, serverLabel, announcements)?.let(notifier::notify)
            previous = current
        }
    }

    private suspend fun selectedLabel(): String? =
        runCatching { configStore.load().selectedConfig()?.displayName }.getOrNull()

    fun onAction(action: IndicatorAction) {
        when (action) {
            IndicatorAction.OPEN -> open()
            IndicatorAction.CONNECT -> scope.launch { connectSelected() }
            IndicatorAction.DISCONNECT -> vpn.stop()
            IndicatorAction.QUIT -> quit()
        }
    }

    fun onCloseRequest() {
        if (kind == IndicatorKind.NONE) exit() else windowVisible.value = false
    }

    private fun open() {
        windowVisible.value = true
        openRequests.update { it + 1 }
    }

    private suspend fun connectSelected() {
        val snapshot = configStore.load()
        val selected = snapshot.selectedConfig()
        if (selected == null) {
            // Nothing to connect to: the window is where a server gets added.
            open()
            return
        }
        serverLabel = selected.displayName
        vpn.start(selected.shareLink, snapshot.dnsChoice())
    }

    private fun quit() {
        val current = vpn.state.value
        val live = current is VpnState.Connecting || current is VpnState.Connected
        if (!live) {
            exit()
            return
        }
        when (quitPrompt()) {
            QuitChoice.DISCONNECT_AND_QUIT -> scope.launch { stopThenExit() }
            QuitChoice.KEEP_TUNNEL -> exit()
            QuitChoice.CANCEL -> Unit
        }
    }

    @Suppress("RedundantSuspendModifier") // false positive: the body suspends inside withTimeoutOrNull
    private suspend fun stopThenExit() {
        vpn.stop()
        withTimeoutOrNull(QUIT_STOP_TIMEOUT_MS) {
            vpn.state.first { it is VpnState.Disconnected || it is VpnState.Error }
        }
        exit()
    }
}
