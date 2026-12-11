package com.github.kvn.androidApp.vpn

import android.net.VpnService
import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.customJson
import com.github.kvn.engine.providerName
import com.github.kvn.session.StartTarget
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.SavedConfig
import kotlin.test.Test
import kotlin.test.assertEquals

class StartKindTest {
    @Test
    fun `the app's start carries its link and DNS`() {
        val dns = DnsChoice.Custom(CustomDnsType.DOH, "9.9.9.9")
        assertEquals(
            StartKind.User(StartTarget.Session(LINK, dns)),
            startKind(KVNVpnService.ACTION_START, fromApp = true, LINK, dns.providerName(), dns.customJson()),
        )
    }

    @Test
    fun `the app's start with no link carries a blank one to the controller`() =
        assertEquals(
            StartKind.User(StartTarget.Session("", DnsChoice.Default)),
            startKind(KVNVpnService.ACTION_START, fromApp = true, link = null, dnsProvider = null, dnsCustom = null),
        )

    @Test
    fun `the app's stop`() =
        assertEquals(StartKind.Stop, startKind(KVNVpnService.ACTION_STOP, fromApp = true, null, null, null))

    @Test
    fun `the tile's start names no server`() =
        assertEquals(StartKind.Saved, startKind(KVNVpnService.ACTION_START_SAVED, fromApp = true, null, null, null))

    @Test
    fun `the always-on action is a system start`() =
        assertEquals(StartKind.System, startKind(VpnService.SERVICE_INTERFACE, fromApp = false, null, null, null))

    @Test
    fun `no intent is a system start`() =
        assertEquals(StartKind.System, startKind(null, fromApp = false, null, null, null))

    @Test
    fun `an unflagged start or stop is a system start whatever its action`() {
        assertEquals(StartKind.System, startKind(KVNVpnService.ACTION_START, fromApp = false, LINK, null, null))
        assertEquals(StartKind.System, startKind(KVNVpnService.ACTION_START_SAVED, fromApp = false, null, null, null))
        assertEquals(StartKind.System, startKind(KVNVpnService.ACTION_STOP, fromApp = false, null, null, null))
    }

    @Test
    fun `a system start gets the selected server and the decoded DNS choice`() {
        val dns = DnsChoice.Preset(DnsProvider.Quad9)
        val snapshot =
            ConfigSnapshot(
                configs = listOf(FIRST, SECOND),
                selectedId = SECOND.id,
                dnsProvider = dns.providerName(),
            )
        assertEquals(StartTarget.Session(SECOND.shareLink, dns), snapshot.systemStartTarget())
    }

    @Test
    fun `a system start gets the first server when the selection is gone`() =
        assertEquals(
            StartTarget.Session(FIRST.shareLink, DnsChoice.Default),
            ConfigSnapshot(configs = listOf(FIRST, SECOND), selectedId = "gone").systemStartTarget(),
        )

    @Test
    fun `a system start gets no server from an empty list`() =
        assertEquals(StartTarget.Refused(StartFailure.NO_SERVER), ConfigSnapshot().systemStartTarget())

    private companion object {
        const val LINK = "vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#first"

        val FIRST = SavedConfig(id = "first", displayName = "first", shareLink = LINK)
        val SECOND =
            SavedConfig(
                id = "second",
                displayName = "second",
                shareLink = "vless://bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb@example.com:443#second",
            )
    }
}
