package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.VpnState
import kotlin.test.Test
import kotlin.test.assertEquals

class VpnNotificationTextTest {
    private val zeroRates = TrafficRates(0L, 0L)

    @Test
    fun `title Connecting`() = assertEquals("Connecting…", notificationTitle(VpnState.Connecting, tag = null))

    @Test
    fun `title Connected with tag`() =
        assertEquals("my-server", notificationTitle(VpnState.Connected(), tag = "my-server"))

    @Test
    fun `title Connected without tag falls back to Connected`() =
        assertEquals("Connected", notificationTitle(VpnState.Connected(), tag = null))

    @Test
    fun `title Connected with blank tag falls back to Connected`() =
        assertEquals("Connected", notificationTitle(VpnState.Connected(), tag = "  "))

    @Test
    fun `title Disconnecting`() =
        assertEquals("Disconnecting…", notificationTitle(VpnState.Disconnecting, tag = "anything"))

    @Test
    fun `title Disconnected`() = assertEquals("KVN", notificationTitle(VpnState.Disconnected, tag = null))

    @Test
    fun `title Error`() = assertEquals("Error", notificationTitle(VpnState.Error("anything"), tag = null))

    @Test
    fun `text Connecting`() = assertEquals("Establishing tunnel", notificationText(VpnState.Connecting, zeroRates))

    @Test
    fun `text Connected renders rates and totals`() =
        assertEquals(
            "↑23K/s · 12K  ↓1.4M/s · 287M",
            notificationText(
                VpnState.Connected(uploadBytes = 12_000L, downloadBytes = 287_000_000L),
                TrafficRates(uploadBytesPerSec = 23_000L, downloadBytesPerSec = 1_400_000L),
            ),
        )

    @Test
    fun `text Disconnecting`() = assertEquals("Tearing down", notificationText(VpnState.Disconnecting, zeroRates))

    @Test
    fun `text Disconnected`() = assertEquals("Disconnected", notificationText(VpnState.Disconnected, zeroRates))

    @Test
    fun `text Error renders the reason verbatim`() =
        assertEquals(
            "shoes failed to start",
            notificationText(VpnState.Error("shoes failed to start"), zeroRates),
        )
}
