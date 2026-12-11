package com.github.kvn.desktopApp.tray

import com.github.kvn.engine.OutdatedHelper
import com.github.kvn.engine.ResolverRefusal
import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.VpnState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private val strings =
    AnnouncementStrings(
        connectedTitle = "Connected",
        connectedBody = { "via $it" },
        disconnectedTitle = "Disconnected",
        disconnectedBody = "direct again",
        errorTitle = "VPN error",
        adoptedTitle = "Already connected",
        adoptedBody = { "was running via $it" },
        refusalBody = { "no v6 for ${it.resolver}" },
        startFailureBody = { "cannot start: $it" },
        outdatedHelperBody = { "update ${it.engineVersion} to ${it.minimum}" },
    )

class AnnouncementTest {
    private fun announce(
        previous: VpnState?,
        current: VpnState,
        adopted: Boolean = false,
    ) = announcementFor(previous, current, "srv", strings, adopted)

    @Test
    fun connectingToConnectedAnnouncesTheServer() {
        assertEquals(Announcement("Connected", "via srv"), announce(VpnState.Connecting, VpnState.Connected()))
    }

    @Test
    fun countersTickingIsNotATransition() {
        assertNull(announce(VpnState.Connected(1, 1), VpnState.Connected(2, 2)))
    }

    @Test
    fun aRequestedStopAnnouncesDisconnected() {
        val stopped = announce(VpnState.Disconnecting, VpnState.Disconnected)
        assertEquals(Announcement("Disconnected", "direct again"), stopped)
    }

    @Test
    fun aStopObservedWithoutItsDisconnectingStepStillAnnounces() {
        val stopped = announce(VpnState.Connected(3, 3), VpnState.Disconnected)
        assertEquals(Announcement("Disconnected", "direct again"), stopped)
    }

    @Test
    fun startingUpDisconnectedSaysNothing() {
        assertNull(announce(null, VpnState.Disconnected))
        assertNull(announce(VpnState.Disconnected, VpnState.Connecting))
    }

    @Test
    fun anErrorCarriesTheEnginesReason() {
        val died = announce(VpnState.Connected(), VpnState.Error("the engine stopped"))
        assertEquals(Announcement("VPN error", "the engine stopped"), died)
        assertNull(announce(VpnState.Error("a"), VpnState.Error("a")))
    }

    @Test
    fun aRefusedResolverIsAnnouncedInTheBundlesWords() {
        val refusal = ResolverRefusal("2606:4700:4700::1111", ResolverRefusal.Reason.PLATFORM_DROPS_IPV6)
        val error = VpnState.Error(refusal.message(), refusal = refusal)
        assertEquals(Announcement("VPN error", "no v6 for 2606:4700:4700::1111"), announce(VpnState.Connecting, error))
    }

    @Test
    fun anOutdatedHelperIsAnnouncedInTheBundlesWords() {
        val outdated = OutdatedHelper("0.9.2", "0.9.3")
        val error = VpnState.Error(outdated.message(), outdatedHelper = outdated)
        assertEquals(Announcement("VPN error", "update 0.9.2 to 0.9.3"), announce(VpnState.Connecting, error))
    }

    @Test
    fun aMissingHelperIsAnnouncedInTheBundlesWords() {
        val failure = StartFailure.NO_HELPER
        val error = VpnState.Error(failure.message(), startFailure = failure)
        assertEquals(Announcement("VPN error", "cannot start: NO_HELPER"), announce(VpnState.Connecting, error))
    }

    @Test
    fun aSessionFoundAtStartupIsAdoptedNotConnected() {
        val adopted = Announcement("Already connected", "was running via srv")
        assertEquals(adopted, announce(null, VpnState.Connected(5, 5), adopted = true))
        // The controller starts Disconnected and adopts asynchronously, so this is the usual shape.
        assertEquals(adopted, announce(VpnState.Disconnected, VpnState.Connected(5, 5), adopted = true))
    }

    /**
     * The controller says whether a session was adopted; the states do not.
     * A Connected seen straight after Disconnected is a session of our own
     * whose Connecting step a conflated flow skipped — unless the controller
     * says otherwise, it is "connected", not "already connected".
     */
    @Test
    fun aConnectedWithoutAVisibleConnectingIsStillOursUnlessTheControllerSaysAdopted() {
        val connected = Announcement("Connected", "via srv")
        assertEquals(connected, announce(VpnState.Disconnected, VpnState.Connected()))
        assertEquals(connected, announce(null, VpnState.Connected()))
    }
}
