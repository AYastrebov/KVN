package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.VpnState
import kotlin.test.Test
import kotlin.test.assertEquals

class VpnNotificationTextTest {

    @Test
    fun `Connecting renders ellipsis`() {
        assertEquals("Connecting…", notificationText(VpnState.Connecting, tag = null))
    }

    @Test
    fun `Connected with tag renders 'Connected to TAG'`() {
        assertEquals("Connected to my-server", notificationText(VpnState.Connected(), tag = "my-server"))
    }

    @Test
    fun `Connected without tag renders bare 'Connected'`() {
        assertEquals("Connected", notificationText(VpnState.Connected(), tag = null))
    }

    @Test
    fun `Disconnecting renders ellipsis`() {
        assertEquals("Disconnecting…", notificationText(VpnState.Disconnecting, tag = "anything"))
    }

    @Test
    fun `Error renders 'Error colon REASON'`() {
        assertEquals(
            "Error: shoes failed to start",
            notificationText(VpnState.Error("shoes failed to start"), tag = null),
        )
    }
}
