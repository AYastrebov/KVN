package com.github.kvn.desktopApp.tray

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.VpnState
import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val announcementStrings =
    AnnouncementStrings(
        connectedTitle = "Connected",
        connectedBody = { "via $it" },
        disconnectedTitle = "Disconnected",
        disconnectedBody = "direct",
        errorTitle = "Error",
        adoptedTitle = "Adopted",
        adoptedBody = { "already via $it" },
    )

private val quitStrings = QuitStrings("Quit", "body", "body uncertain", "Disconnect and quit", "Keep", "Cancel")

private val server = SavedConfig(id = "one", displayName = "Berlin", shareLink = "vless://u@h:443#Berlin")

class IndicatorControllerTest {
    private class FakeVpn : VpnController {
        override val state = MutableStateFlow<VpnState>(VpnState.Disconnected)
        override val warnings: SharedFlow<VpnWarning> = MutableSharedFlow()
        val starts = mutableListOf<Pair<String, DnsChoice>>()
        var stops = 0

        /** What a stop settles into: Disconnected normally, an Error when the daemon fails to tear down. */
        var stopResult: VpnState = VpnState.Disconnected

        override fun start(
            shareLink: String,
            dns: DnsChoice,
        ) {
            starts += shareLink to dns
            state.value = VpnState.Connecting
        }

        override fun stop() {
            stops += 1
            state.value = stopResult
        }
    }

    private class MemoryStore(
        var snapshot: ConfigSnapshot,
    ) : ConfigStore {
        override suspend fun load(): ConfigSnapshot = snapshot

        override suspend fun save(snapshot: ConfigSnapshot) {
            this.snapshot = snapshot
        }
    }

    private class RecordingNotifier : Notifier {
        val sent = mutableListOf<Announcement>()

        override fun notify(announcement: Announcement) {
            sent += announcement
        }
    }

    // The test is this controller's composition root, so the dispatcher is decided here, not injected.
    @Suppress("InjectDispatcher")
    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    private val vpn = FakeVpn()
    private val store =
        MemoryStore(ConfigSnapshot(configs = listOf(server), selectedId = server.id, dnsProvider = "Cloudflare"))
    private val notifier = RecordingNotifier()
    private var quitChoice = QuitChoice.CANCEL
    private val prompts = mutableListOf<Boolean>()
    private var exits = 0

    private fun controller(kind: IndicatorKind = IndicatorKind.SNI): IndicatorController =
        IndicatorController(
            vpn = vpn,
            configStore = store,
            notifier = notifier,
            kind = kind,
            words = TrayStrings(testStrings, announcementStrings, quitStrings),
            scope = testScope,
        ).also {
            it.exit = { exits += 1 }
            it.quitPrompt = { confirmedLive ->
                prompts += confirmedLive
                quitChoice
            }
        }

    @Test
    fun theIndicatorFollowsTheVpnState() {
        val c = controller()
        assertEquals<IndicatorIcon>(IndicatorIcon.IDLE, c.state.value.icon)
        vpn.state.value = VpnState.Connecting
        assertEquals<IndicatorIcon>(IndicatorIcon.CONNECTING, c.state.value.icon)
        assertEquals("connecting to Berlin", c.state.value.tooltip)
        vpn.state.value = VpnState.Connected()
        assertEquals<IndicatorIcon>(IndicatorIcon.CONNECTED, c.state.value.icon)
    }

    @Test
    fun connectStartsTheSelectedServerWithItsDns() {
        controller().onAction(IndicatorAction.CONNECT)
        val cloudflare: DnsChoice = DnsChoice.Preset(DnsProvider.Cloudflare)
        assertEquals(listOf(server.shareLink to cloudflare), vpn.starts)
    }

    @Test
    fun connectWithNothingSavedOpensTheWindowInstead() {
        store.snapshot = ConfigSnapshot()
        val c = controller()
        c.windowVisible.value = false
        c.onAction(IndicatorAction.CONNECT)
        assertTrue(vpn.starts.isEmpty())
        assertTrue(c.windowVisible.value)
    }

    @Test
    fun disconnectStopsAndOpenShowsTheWindowAgain() {
        val c = controller()
        c.onAction(IndicatorAction.DISCONNECT)
        assertEquals(1, vpn.stops)
        c.windowVisible.value = false
        c.onAction(IndicatorAction.OPEN)
        assertTrue(c.windowVisible.value)
        assertEquals(1, c.openRequests.value)
    }

    @Test
    fun closeHidesWithAnIndicatorAndExitsWithout() {
        val withTray = controller(IndicatorKind.AWT)
        withTray.onCloseRequest()
        assertFalse(withTray.windowVisible.value)
        assertEquals(0, exits)
        controller(IndicatorKind.NONE).onCloseRequest()
        assertEquals(1, exits)
    }

    @Test
    fun theLabelIsMaskedWhenAddressesAreHidden() {
        val unnamed = SavedConfig(id = "two", displayName = "h:443", shareLink = "vless://u@h:443")
        store.snapshot = ConfigSnapshot(configs = listOf(unnamed), selectedId = unnamed.id, hideAddresses = true)
        val c = controller()
        vpn.state.value = VpnState.Connecting
        val tooltip = c.state.value.tooltip
        assertFalse("h:443" in tooltip, tooltip)
        c.onAction(IndicatorAction.CONNECT)
        vpn.state.value = VpnState.Connected()
        val body = notifier.sent.single().body
        assertFalse("h:443" in body, body)
    }

    @Test
    fun closeExitsWhenTheIndicatorHasGoneAway() {
        val c = controller(IndicatorKind.SNI)
        c.indicatorAvailable = { false }
        c.onCloseRequest()
        assertTrue(c.windowVisible.value)
        assertEquals(1, exits)
    }

    @Test
    fun quitWhileDisconnectedJustExits() {
        controller().onAction(IndicatorAction.QUIT)
        assertEquals(1, exits)
        assertEquals(0, vpn.stops)
    }

    @Test
    fun quitWhileConnectedHonoursEachAnswer() {
        vpn.state.value = VpnState.Connected()
        val c = controller()
        quitChoice = QuitChoice.CANCEL
        c.onAction(IndicatorAction.QUIT)
        assertEquals(0, exits)
        quitChoice = QuitChoice.KEEP_TUNNEL
        c.onAction(IndicatorAction.QUIT)
        assertEquals(1, exits)
        assertEquals(0, vpn.stops)
        vpn.state.value = VpnState.Connected()
        quitChoice = QuitChoice.DISCONNECT_AND_QUIT
        c.onAction(IndicatorAction.QUIT)
        assertEquals(1, vpn.stops)
        assertEquals(2, exits)
    }

    @Test
    fun quitInAnUncertainStateAsksWithoutClaimingTheTunnelIsUp() {
        val c = controller()
        vpn.state.value = VpnState.Error("failed to stop")
        c.onAction(IndicatorAction.QUIT)
        vpn.state.value = VpnState.Disconnecting
        c.onAction(IndicatorAction.QUIT)
        assertEquals(listOf(false, false), prompts)
        assertEquals(0, exits)
        vpn.state.value = VpnState.Connected()
        c.onAction(IndicatorAction.QUIT)
        assertEquals(listOf(false, false, true), prompts)
    }

    @Test
    fun aStopThatFailsKeepsTheAppAndShowsTheWindow() {
        vpn.state.value = VpnState.Connected()
        vpn.stopResult = VpnState.Error("the daemon refused")
        val c = controller()
        c.windowVisible.value = false
        quitChoice = QuitChoice.DISCONNECT_AND_QUIT
        c.onAction(IndicatorAction.QUIT)
        assertEquals(1, vpn.stops)
        assertEquals(0, exits)
        assertTrue(c.windowVisible.value)
    }

    @Test
    fun announcesTransitionsAndNotCounters() {
        controller()
        vpn.state.value = VpnState.Connecting
        vpn.state.value = VpnState.Connected(1, 1)
        vpn.state.value = VpnState.Connected(2, 2)
        vpn.state.value = VpnState.Disconnecting
        vpn.state.value = VpnState.Disconnected
        val seen = notifier.sent.map { it.title to it.body }
        assertEquals(listOf("Connected" to "via Berlin", "Disconnected" to "direct"), seen)
    }

    @Test
    fun aStopTheCollectorSawLateIsStillAnnounced() {
        controller()
        vpn.state.value = VpnState.Connecting
        vpn.state.value = VpnState.Connected()
        // No Disconnecting in between: a conflated StateFlow can skip it.
        vpn.state.value = VpnState.Disconnected
        assertEquals(listOf("Connected", "Disconnected"), notifier.sent.map { it.title })
    }

    @Test
    fun aSessionAlreadyRunningIsAnnouncedAsAdopted() {
        controller()
        vpn.state.value = VpnState.Connected(9, 9)
        assertEquals(listOf(Announcement("Adopted", "already via Berlin")), notifier.sent)
    }
}
