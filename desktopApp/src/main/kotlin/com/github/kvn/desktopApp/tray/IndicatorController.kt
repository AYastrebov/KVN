package com.github.kvn.desktopApp.tray

import com.github.kvn.desktopApp.uninstall.UninstallChoice
import com.github.kvn.desktopApp.uninstall.UninstallReport
import com.github.kvn.desktopApp.uninstall.UserDataRemovalException
import com.github.kvn.engine.VpnState
import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.displayNameMasked
import com.github.kvn.viewmodel.dnsChoice
import com.github.kvn.viewmodel.selectedConfig
import com.github.kvn.vpn.VpnController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/** How long Disconnect-and-quit waits for the engine before leaving anyway. */
private const val QUIT_STOP_TIMEOUT_MS = 10_000L

/**
 * Ties the VPN controller's state to whatever shows it, and owns what the
 * indicator can do: open the window, connect the selected server, disconnect,
 * uninstall KVN, quit. Platform-free — both renderers collect
 * [state] and call [onAction].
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
    /** Whether the current Connected was found running rather than started here; see `TunnelController.adopted`. */
    private val adopted: StateFlow<Boolean> = MutableStateFlow(false),
    private val notifier: Notifier,
    private val kind: IndicatorKind,
    words: TrayStrings,
    private val scope: CoroutineScope,
    /** Whether Uninstall KVN is offered; see [indicatorStateFor]. */
    private val uninstallOffered: Boolean = false,
) {
    private val strings = words.indicator
    private val announcements = words.announcements
    private val _state = MutableStateFlow(indicatorStateFor(vpn.state.value, null, strings, uninstallOffered))
    val state: StateFlow<IndicatorState> = _state.asStateFlow()

    val windowVisible = MutableStateFlow(true)

    /** Bumped on every Open, so a window that is already visible still comes to the front. */
    val openRequests = MutableStateFlow(0)

    /** Set by the composition root to `exitApplication`; a no-op until there is one. */
    @Volatile
    var exit: () -> Unit = {}

    /**
     * Asks the user what Quit should do with a tunnel that is, or may still
     * be, up. The argument says which: `true` for Connecting or Connected,
     * `false` for an Error or a stop still in flight — states that do not
     * confirm the tunnel is down, and the prompt words them differently.
     * Cancel until something real is installed.
     */
    @Volatile
    var quitPrompt: (confirmedLive: Boolean) -> QuitChoice = { QuitChoice.CANCEL }

    /**
     * Asks before uninstalling; the user's choice, or null for Cancel. The
     * arguments say a tunnel is, or may be, up and will be stopped first, and
     * whether the system helper is installed. Cancel until something real is
     * installed.
     */
    @Volatile
    var uninstallPrompt: (tunnelUp: Boolean, helperInstalled: Boolean) -> UninstallChoice? = { _, _ -> null }

    /** Runs the elevated system step of the uninstall. */
    @Volatile
    var performUninstall: suspend (UninstallChoice) -> Result<UninstallReport> =
        { Result.failure(IllegalStateException("nothing to uninstall")) }

    /**
     * Trashes the bundle and tells the user how it went, before the app quits.
     * The first argument says whether a system helper was installed, which
     * words the message when the move fails; the second, that the last
     * session's routes or DNS may remain, which adds a warning.
     */
    @Volatile
    var uninstalled: (helperWasInstalled: Boolean, routesMayRemain: Boolean) -> Unit = { _, _ -> }

    /**
     * Run last before the app quits after an uninstall that removed the
     * user's data: releases the single-instance lock and deletes the
     * directory the uninstall had to leave it in.
     */
    @Volatile
    var removeInstanceLock: () -> Unit = {}

    /**
     * Tells the user why everything is still in place, or, when
     * [helperRemoved], what was left after the helper went.
     */
    @Volatile
    var uninstallFailed: (detail: String, helperRemoved: Boolean) -> Unit = { _, _ -> }

    /** Whether the system helper is installed; the prompt words itself from it. */
    @Volatile
    var helperInstalled: () -> Boolean = { false }

    /**
     * Whether an indicator is on screen *now*, not whether one was chosen at
     * startup: a tray host can go away while the app runs (GNOME's extension
     * disabled, the shell restarting), and hiding the window then would leave
     * the app with nothing to reopen or quit it from. The renderer keeps this
     * current; the default answers for AWT and none.
     */
    @Volatile
    var indicatorAvailable: () -> Boolean = { kind != IndicatorKind.NONE }

    @Volatile
    private var serverLabel: String? = null

    /**
     * Announcements leave through here, delivered in order by one worker, so
     * the state collector never waits on the notification server: a
     * `DbusNotifier.notify` blocks until the server answers, and a server
     * that stalls would otherwise keep the icon on Connected after the
     * tunnel is down.
     */
    private val outbox = Channel<Announcement>(Channel.UNLIMITED)

    /** One Connect at a time, so two clicks cannot both reach `vpn.start`. */
    private val connectRequests = Mutex()

    /**
     * Set from an Uninstall the user confirmed until it fails or the app exits.
     * While it is, a second Uninstall and a Connect from here are refused: the
     * elevated uninstall can wait minutes on a password, and a tunnel started
     * meanwhile would be torn down by it, behind the controller's back.
     */
    private val removing = AtomicBoolean(false)

    init {
        // UNDISPATCHED so the first state is reflected before the constructor
        // returns and a renderer built right after sees the real icon.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { follow() }
        scope.launch { for (announcement in outbox) notifier.notify(announcement) }
    }

    private suspend fun follow() {
        var previous: VpnState? = null
        vpn.state.collect { current ->
            if (current is VpnState.Connecting || (current is VpnState.Connected && previous !is VpnState.Connected)) {
                serverLabel = selectedLabel()
            }
            _state.value = indicatorStateFor(current, serverLabel, strings, uninstallOffered)
            announcementFor(previous, current, serverLabel, announcements, adopted.value)?.let { outbox.trySend(it) }
            previous = current
        }
    }

    /** The selected server's name, masked when the user hides addresses: tooltips and notifications too. */
    private suspend fun selectedLabel(): String? =
        runCatching {
            val snapshot = configStore.load()
            snapshot.selectedConfig()?.displayNameMasked(snapshot.hideAddresses)
        }.getOrNull()

    fun onAction(action: IndicatorAction) {
        when (action) {
            IndicatorAction.OPEN -> open()
            IndicatorAction.CONNECT -> if (!removing.get()) scope.launch { connectSelected() }
            IndicatorAction.DISCONNECT -> vpn.stop()
            IndicatorAction.UNINSTALL -> uninstall()
            IndicatorAction.QUIT -> quit()
        }
    }

    fun onCloseRequest() {
        if (indicatorAvailable()) windowVisible.value = false else exit()
    }

    private fun open() {
        windowVisible.value = true
        openRequests.update { it + 1 }
    }

    private suspend fun connectSelected() =
        connectRequests.withLock {
            val snapshot = configStore.load()
            val selected = snapshot.selectedConfig()
            if (selected == null) {
                // Nothing to connect to: the window is where a server gets added.
                open()
                return@withLock
            }
            // Re-read after the load, not before: the snapshot can take a
            // while, and a session started from the window meanwhile — or a
            // stop under way — must not get a second Start, which the daemon
            // refuses with ALREADY_EXISTS and the UI would then show as Error
            // over a live tunnel. Error itself is a state to retry from.
            if (vpn.state.value.excludesAnotherStart() || removing.get()) return@withLock
            serverLabel = selected.displayNameMasked(snapshot.hideAddresses)
            vpn.start(selected.shareLink, snapshot.dnsChoice())
        }

    private fun VpnState.excludesAnotherStart(): Boolean =
        this is VpnState.Connecting || this is VpnState.Connected || this is VpnState.Disconnecting

    private fun quit() {
        val current = vpn.state.value
        // Only Disconnected confirms there is nothing to leave behind. An
        // Error may be "failed to stop — the tunnel may still be running", and
        // Disconnecting is a stop whose outcome is not in yet; both get the
        // prompt, worded as uncertainty.
        if (current is VpnState.Disconnected) {
            exit()
            return
        }
        val confirmedLive = current is VpnState.Connecting || current is VpnState.Connected
        when (quitPrompt(confirmedLive)) {
            // Leaves only on a confirmed Disconnected. A stop that fails or
            // times out means the tunnel may still be up, and exiting then
            // would take the one indicator of it away; the window is shown
            // instead so the failure stays visible and leaving is an explicit
            // choice again.
            QuitChoice.DISCONNECT_AND_QUIT -> scope.launch { if (stopAndConfirm()) exit() else open() }
            QuitChoice.KEEP_TUNNEL -> exit()
            QuitChoice.CANCEL -> Unit
        }
    }

    /**
     * Uninstalls KVN and quits: the system step runs first, and only when it
     * succeeds is the bundle trashed, so a failure leaves everything in place.
     *
     * A tunnel is stopped through the controller first, so the UI follows the
     * stop as it would any other; `shoesd uninstall` would revert it anyway,
     * but behind the controller's back. A stop that does not confirm leaves
     * the helper in place and shows the window, as Disconnect-and-quit does.
     */
    private fun uninstall() {
        if (vpn.state.value is VpnState.Disconnecting || !removing.compareAndSet(false, true)) return
        val hadHelper = helperInstalled()
        val choice = uninstallPrompt(vpn.state.value !is VpnState.Disconnected, hadHelper)
        if (choice == null) {
            removing.set(false)
            return
        }
        scope.launch {
            // Read again, not the answer the prompt was worded from: the
            // dialog is modal and can sit open while a Connect from the window
            // or an adopted session changes the state underneath it.
            val tunnelUp = vpn.state.value !is VpnState.Disconnected
            if (tunnelUp && !stopAndConfirm()) {
                removing.set(false)
                open()
                return@launch
            }
            // A throw from the removal is a failure like any other, so the
            // guard is released either way; only a cancellation goes on up.
            runCatching { performUninstall(choice).getOrThrow() }
                .onSuccess { report ->
                    uninstalled(hadHelper, report.routesMayRemain)
                    if (!choice.keepUserData) removeInstanceLock()
                    exit()
                }.onFailure {
                    removing.set(false)
                    if (it is CancellationException) throw it
                    // With no helper there was none to remove, whatever step failed.
                    uninstallFailed(it.message.orEmpty(), it is UserDataRemovalException && hadHelper)
                }
        }
    }

    /** Stops the tunnel; true once Disconnected is confirmed within [QUIT_STOP_TIMEOUT_MS]. */
    @Suppress("RedundantSuspendModifier") // false positive: the body suspends inside withTimeoutOrNull
    private suspend fun stopAndConfirm(): Boolean {
        vpn.stop()
        val settled =
            withTimeoutOrNull(QUIT_STOP_TIMEOUT_MS) {
                vpn.state.first { it is VpnState.Disconnected || it is VpnState.Error }
            }
        return settled is VpnState.Disconnected
    }
}
