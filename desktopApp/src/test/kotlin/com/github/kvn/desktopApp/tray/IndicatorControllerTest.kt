package com.github.kvn.desktopApp.tray

import com.github.kvn.desktopApp.uninstall.UninstallChoice
import com.github.kvn.desktopApp.uninstall.UninstallReport
import com.github.kvn.desktopApp.uninstall.UserDataRemovalException
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.VpnState
import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

private val uninstallStrings =
    UninstallStrings(
        "Uninstall",
        "body",
        "no helper",
        "disconnect first",
        "keep",
        "Uninstall",
        "Cancel",
        "done",
        "trash",
        "trash no helper",
        "failed",
        "data failed",
        "routes warning",
    )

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
        /** When set, [load] waits on it — a snapshot that takes a while to arrive. */
        var loadGate: CompletableDeferred<Unit>? = null

        override suspend fun load(): ConfigSnapshot {
            loadGate?.await()
            return snapshot
        }

        override suspend fun loadOrThrow(): ConfigSnapshot = load()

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
    private val adopted = MutableStateFlow(false)
    private var quitChoice = QuitChoice.CANCEL
    private val prompts = mutableListOf<Boolean>()
    private var exits = 0
    private var uninstallAnswer: UninstallChoice? = null
    private val uninstallPrompts = mutableListOf<Pair<Boolean, Boolean>>()
    private val uninstallChoices = mutableListOf<UninstallChoice>()
    private var helperIsInstalled = false
    private val order = mutableListOf<String>()
    private var removal: Result<UninstallReport> = Result.success(UninstallReport())
    private val noticeRouteFlags = mutableListOf<Boolean>()

    /** When set, the removal throws it instead of returning [removal]. */
    private var removalThrows: Exception? = null

    /** When set, the removal waits on it — an administrator prompt still open. */
    private var removalGate: CompletableDeferred<Unit>? = null

    /** Runs while the confirmation is up, before it answers — what the user does with the dialog open. */
    private var whileConfirming: () -> Unit = {}
    private var removals = 0
    private var removedNotices = 0
    private val noticeHelperFlags = mutableListOf<Boolean>()
    private val failureHelperFlags = mutableListOf<Boolean>()
    private val removalFailures = mutableListOf<String>()

    private fun controller(
        kind: IndicatorKind = IndicatorKind.SNI,
        notifier: Notifier = this.notifier,
        scope: CoroutineScope = testScope,
        uninstallOffered: Boolean = false,
    ): IndicatorController =
        IndicatorController(
            vpn = vpn,
            configStore = store,
            adopted = adopted,
            notifier = notifier,
            kind = kind,
            words = TrayStrings(testStrings, announcementStrings, quitStrings, uninstallStrings),
            scope = scope,
            uninstallOffered = uninstallOffered,
        ).also {
            it.exit = {
                order += "exit"
                exits += 1
            }
            it.quitPrompt = { confirmedLive ->
                prompts += confirmedLive
                quitChoice
            }
            it.helperInstalled = { helperIsInstalled }
            it.uninstallPrompt = { tunnelUp, helperInstalled ->
                uninstallPrompts += tunnelUp to helperInstalled
                whileConfirming()
                uninstallAnswer
            }
            it.performUninstall = { choice ->
                uninstallChoices += choice
                removals += 1
                removalGate?.await()
                removalThrows?.let { e -> throw e }
                removal
            }
            it.uninstalled = { hadHelper, routesMayRemain ->
                order += "uninstalled"
                removedNotices += 1
                noticeHelperFlags += hadHelper
                noticeRouteFlags += routesMayRemain
            }
            it.removeInstanceLock = { order += "lock removed" }
            it.uninstallFailed = { detail, helperRemoved ->
                removalFailures += detail
                failureHelperFlags += helperRemoved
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
    fun aSecondConnectWhileTheFirstIsUnderWayIsDropped() {
        val c = controller()
        c.onAction(IndicatorAction.CONNECT)
        c.onAction(IndicatorAction.CONNECT)
        assertEquals(1, vpn.starts.size, "the daemon refuses a second Start; the tray must not send one")
    }

    @Test
    fun connectReChecksTheStateOnceTheSnapshotHasLoaded() {
        val slowLoad = CompletableDeferred<Unit>()
        store.loadGate = slowLoad
        val c = controller()
        c.onAction(IndicatorAction.CONNECT)
        // The window connected while the tray was still reading the snapshot.
        vpn.state.value = VpnState.Connected()
        slowLoad.complete(Unit)
        assertTrue(vpn.starts.isEmpty(), "a Start over a live session: ${vpn.starts}")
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
    fun theUninstallEntryIsOfferedOnlyWhenOffered() {
        val offered = { c: IndicatorController ->
            val menu = c.state.value.menu
            menu.any { it.id == MENU_UNINSTALL }
        }
        assertFalse(offered(controller()))
        assertTrue(offered(controller(uninstallOffered = true)))
    }

    @Test
    fun cancelLeavesEverything() {
        uninstallAnswer = null
        val c = controller(uninstallOffered = true)
        c.onAction(IndicatorAction.UNINSTALL)
        assertEquals(0, removals)
        assertEquals(0, exits)
    }

    @Test
    fun theKeepChoiceReachesTheUninstall() {
        uninstallAnswer = UninstallChoice(false)
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf(UninstallChoice(false)), uninstallChoices)
    }

    @Test
    fun thePromptIsToldWhetherTheHelperIsInstalled() {
        helperIsInstalled = true
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf(false to true), uninstallPrompts)
    }

    @Test
    fun uninstalledIsCalledBeforeExit() {
        uninstallAnswer = UninstallChoice(true)
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf("uninstalled", "exit"), order)
    }

    @Test
    fun aKeptRevertRecordReachesTheClosingMessage() {
        uninstallAnswer = UninstallChoice(true)
        removal = Result.success(UninstallReport(routesMayRemain = true))
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf(true), noticeRouteFlags)
        assertEquals(1, exits)
    }

    @Test
    fun removingTheDataReleasesTheInstanceLockLastBeforeExit() {
        uninstallAnswer = UninstallChoice(false)
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf("uninstalled", "lock removed", "exit"), order)
    }

    @Test
    fun aFailedRemovalKeepsTheInstanceLock() {
        uninstallAnswer = UninstallChoice(false)
        removal = Result.failure(UserDataRemovalException("rm failed"))
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertTrue("lock removed" !in order, order.toString())
    }

    @Test
    fun theClosingMessageAppendsTheRoutesWarningOnlyWhenTheRecordWasKept() {
        assertEquals("done", UninstallPrompt.finishedMessage(uninstallStrings, true, true, false))
        assertEquals("done\n\nroutes warning", UninstallPrompt.finishedMessage(uninstallStrings, true, true, true))
        assertEquals("trash\n\nroutes warning", UninstallPrompt.finishedMessage(uninstallStrings, false, true, true))
        assertEquals("trash no helper", UninstallPrompt.finishedMessage(uninstallStrings, false, false, false))
    }

    @Test
    fun uninstallOfferedForIsMacWithTheScriptOnly() {
        assertFalse(uninstallOfferedFor("Linux", true))
        assertFalse(uninstallOfferedFor("Windows 11", true))
        assertFalse(uninstallOfferedFor("Mac OS X", false))
        assertTrue(uninstallOfferedFor("Mac OS X", true))
    }

    @Test
    fun uninstallingAsksFirstAndDoesNothingOnCancel() {
        uninstallAnswer = null
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf(false to false), uninstallPrompts)
        assertEquals(0, removals)
        assertEquals(0, exits)
    }

    @Test
    fun uninstallingWhileDisconnectedRemovesItTellsTheUserAndQuits() {
        uninstallAnswer = UninstallChoice(true)
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(0, vpn.stops)
        assertEquals(1, removals)
        assertEquals(1, removedNotices)
        assertEquals(1, exits)
    }

    /** The tunnel goes down through the controller first, so the UI follows it as it would any stop. */
    @Test
    fun uninstallingWhileConnectedStopsTheTunnelFirst() {
        vpn.state.value = VpnState.Connected()
        uninstallAnswer = UninstallChoice(true)
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf(true to false), uninstallPrompts)
        assertEquals(1, vpn.stops)
        assertEquals(1, removals)
        assertEquals(1, exits)
    }

    /** A tunnel that may still be up must not lose the helper that runs it, nor the app that shows it. */
    @Test
    fun aStopThatDoesNotConfirmLeavesTheHelperAndShowsTheWindow() {
        vpn.state.value = VpnState.Connected()
        vpn.stopResult = VpnState.Error("the daemon refused")
        uninstallAnswer = UninstallChoice(true)
        val c = controller(uninstallOffered = true)
        c.windowVisible.value = false
        c.onAction(IndicatorAction.UNINSTALL)
        assertEquals(0, removals)
        assertEquals(0, exits)
        assertTrue(c.windowVisible.value)
    }

    /**
     * Review on #31: the dialog is modal and can stay open while a session
     * starts. The stop decision is read after the answer, not before the
     * question, so that session is stopped through the controller first.
     */
    @Test
    fun aTunnelThatCameUpWhileConfirmingIsStoppedBeforeRemoval() {
        uninstallAnswer = UninstallChoice(true)
        whileConfirming = { vpn.state.value = VpnState.Connected() }
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf(false to false), uninstallPrompts)
        assertEquals(1, vpn.stops)
        assertEquals(1, removals)
    }

    /**
     * Review on #31: while the elevated uninstall waits on a password, a
     * second Remove would raise a second prompt and a Connect would start a
     * tunnel the uninstall then tears down. Both are refused until it ends.
     */
    @Test
    fun aRemovalInProgressRefusesAnotherRemoveAndAConnect() {
        uninstallAnswer = UninstallChoice(true)
        removalGate = CompletableDeferred()
        val c = controller(uninstallOffered = true)
        c.onAction(IndicatorAction.UNINSTALL)
        c.onAction(IndicatorAction.UNINSTALL)
        c.onAction(IndicatorAction.CONNECT)
        assertEquals(1, uninstallPrompts.size)
        assertTrue(vpn.starts.isEmpty())

        removalGate?.complete(Unit)
        assertEquals(1, exits)
    }

    /** A removal that failed lets the user try again, and connect. */
    @Test
    fun aFailedRemovalCanBeRetried() {
        uninstallAnswer = UninstallChoice(true)
        removal = Result.failure(IllegalStateException("Removal was cancelled."))
        val c = controller(uninstallOffered = true)
        c.onAction(IndicatorAction.UNINSTALL)
        c.onAction(IndicatorAction.UNINSTALL)
        assertEquals(2, uninstallPrompts.size)
        c.onAction(IndicatorAction.CONNECT)
        assertEquals(1, vpn.starts.size)
    }

    @Test
    fun aFailedRemovalIsShownAndTheAppStays() {
        uninstallAnswer = UninstallChoice(true)
        removal = Result.failure(IllegalStateException("Removal was cancelled."))
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf("Removal was cancelled."), removalFailures)
        assertEquals(0, removedNotices)
        assertEquals(0, exits)
    }

    @Test
    fun aFailureAfterTheHelperWentIsFlaggedAsSuch() {
        uninstallAnswer = UninstallChoice(false)
        helperIsInstalled = true
        removal = Result.failure(UserDataRemovalException("rm failed"))
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf("rm failed"), removalFailures)
        assertEquals(listOf(true), failureHelperFlags)
        assertEquals(0, exits)
    }

    /** Final review on #63: with no helper installed there was none to remove. */
    @Test
    fun aUserDataFailureWithNoHelperIsNotFlaggedAsHelperRemoved() {
        uninstallAnswer = UninstallChoice(false)
        helperIsInstalled = false
        removal = Result.failure(UserDataRemovalException("rm failed"))
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf("rm failed"), removalFailures)
        assertEquals(listOf(false), failureHelperFlags)
    }

    /** Review on #63: a removal that throws must not leave the guard set. */
    @Test
    fun aRemovalThatThrowsIsShownAndCanBeRetried() {
        uninstallAnswer = UninstallChoice(true)
        removalThrows = IllegalStateException("could not start")
        val c = controller(uninstallOffered = true)
        c.onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf("could not start"), removalFailures)
        c.onAction(IndicatorAction.UNINSTALL)
        assertEquals(2, uninstallPrompts.size)
        assertEquals(0, exits)
    }

    @Test
    fun anOrdinaryFailureIsNotFlaggedAsHelperRemoved() {
        uninstallAnswer = UninstallChoice(true)
        removal = Result.failure(IllegalStateException("Removal was cancelled."))
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf(false), failureHelperFlags)
    }

    @Test
    fun theFinishedNoticeLearnsWhetherAHelperWasInstalled() {
        uninstallAnswer = UninstallChoice(true)
        helperIsInstalled = true
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf(true), noticeHelperFlags)
    }

    @Test
    fun theFinishedNoticeSaysWhenNoHelperWasInstalled() {
        uninstallAnswer = UninstallChoice(true)
        helperIsInstalled = false
        controller(uninstallOffered = true).onAction(IndicatorAction.UNINSTALL)
        assertEquals(listOf(false), noticeHelperFlags)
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
        adopted.value = true
        vpn.state.value = VpnState.Connected(9, 9)
        assertEquals(listOf(Announcement("Adopted", "already via Berlin")), notifier.sent)
    }

    @Test
    fun aConnectedWhoseConnectingWasConflatedAwayIsStillOurs() {
        controller()
        vpn.state.value = VpnState.Connected(9, 9)
        assertEquals(listOf(Announcement("Connected", "via Berlin")), notifier.sent)
    }

    /**
     * A notification server that does not answer must not hold the icon
     * on a stale state: the state collector hands announcements to a worker
     * and moves on, and the worker delivers them in order once it can.
     */
    @Test
    fun aStalledNotificationDoesNotHoldUpTheIcon() {
        val gate = CountDownLatch(1)
        val stalled =
            object : Notifier {
                val delivered = CopyOnWriteArrayList<String>()

                override fun notify(announcement: Announcement) {
                    gate.await(REAL_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    delivered += announcement.title
                }
            }

        // A real multi-threaded scope: the point is that the worker blocks on another thread.
        @Suppress("InjectDispatcher")
        val c = controller(notifier = stalled, scope = CoroutineScope(Dispatchers.Default))
        vpn.state.value = VpnState.Connecting
        assertTrue(awaitReal { c.state.value.icon == IndicatorIcon.CONNECTING })
        vpn.state.value = VpnState.Connected()
        assertTrue(awaitReal { c.state.value.icon == IndicatorIcon.CONNECTED })
        vpn.state.value = VpnState.Disconnected
        assertTrue(awaitReal { c.state.value.icon == IndicatorIcon.IDLE }, "the icon waited on the notification")
        assertTrue(stalled.delivered.isEmpty(), "nothing can have been delivered while the server stalls")
        gate.countDown()
        assertTrue(awaitReal { stalled.delivered.size == 2 }, "delivered: ${stalled.delivered}")
        assertEquals(listOf("Connected", "Disconnected"), stalled.delivered)
    }

    private fun awaitReal(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REAL_WAIT_TIMEOUT_MS)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
        return condition()
    }

    private companion object {
        const val REAL_WAIT_TIMEOUT_MS = 5000L
        const val POLL_MS = 10L
    }
}
