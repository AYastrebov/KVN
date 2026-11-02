package com.github.kvn.component

import com.github.kvn.engine.OpenConnectConfig
import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** Made-up KeenDNS names and secrets, shaped like what a Keenetic router shows. */
class ServerAddressPasteTest {
    @Test
    fun `a Keenetic OpenConnect address fills host and camouflage and the server saves`() {
        val state = ConfigFormState(FormProtocol.OPENCONNECT, null, "Keenetic")
        state.updateAddress("https://9413.example.keenetic.pro/?Abc123secret")
        state.username = "vpnuser"
        state.password = "pw"

        assertEquals("9413.example.keenetic.pro", state.address)
        assertEquals("Abc123secret", state.camouflageSecret)
        assertEquals("443", state.port)
        val saved = assertIs<OpenConnectConfig>(parseShareLink(state.toInput().toShareLink()))
        assertEquals("9413.example.keenetic.pro", saved.host)
        assertEquals("Abc123secret", saved.camouflageSecret)
        assertEquals(OpenConnectConfig.DEFAULT_PATH, saved.path)
    }

    @Test
    fun `a port and an OpenConnect path in the pasted address move to their fields`() {
        val state = ConfigFormState(FormProtocol.OPENCONNECT, null, "ocserv")
        state.updateAddress("https://vpn.example.org:4443/staff?s3cret")

        assertEquals("vpn.example.org", state.address)
        assertEquals("4443", state.port)
        assertEquals("/staff", state.ocPath)
        assertEquals("s3cret", state.camouflageSecret)
    }

    @Test
    fun `an SSTP address without a scheme still gives up its secret`() {
        val state = ConfigFormState(FormProtocol.SSTP, null, "Keenetic SSTP")
        state.updateAddress("9413.example.keenetic.pro?Abc123secret")
        state.username = "vpnuser"
        state.password = "pw"

        assertEquals("9413.example.keenetic.pro", state.address)
        val saved = assertIs<SstpConfig>(parseShareLink(state.toInput().toShareLink()))
        assertEquals("Abc123secret", saved.camouflageSecret)
    }

    @Test
    fun `typing a host is left alone even with a slash or a colon`() {
        val state = ConfigFormState(FormProtocol.OPENCONNECT, null, "x")
        state.updateAddress("vpn.example.org/gr")
        assertEquals("vpn.example.org/gr", state.address)
        state.updateAddress("vpn.example.org:44")
        assertEquals("vpn.example.org:44", state.address)
    }

    @Test
    fun `an address typed one key at a time is never split mid-word`() {
        val state = ConfigFormState(FormProtocol.SSTP, null, "x")
        "9413.example.keenetic.pro?Abc123".forEach { state.updateAddress(state.address + it) }
        assertEquals("9413.example.keenetic.pro?Abc123", state.address)
        assertEquals("", state.camouflageSecret)
    }

    @Test
    fun `a paste over a longer selection is still a paste`() {
        val state = ConfigFormState(FormProtocol.OPENCONNECT, null, "x")
        state.updateAddress("long-existing-vpn-gateway.example.org")
        state.updateAddress("https://vpn.example.org/?k")
        assertEquals("vpn.example.org", state.address)
        assertEquals("k", state.camouflageSecret)
    }

    @Test
    fun `a second pasted address resets what it leaves out`() {
        val state = ConfigFormState(FormProtocol.OPENCONNECT, null, "x")
        state.updateAddress("https://a.example.org:4443/staff?oldsecret")
        state.updateAddress("")
        state.updateAddress("https://b.example.org/")
        assertEquals("b.example.org", state.address)
        assertEquals("443", state.port)
        assertEquals("", state.ocPath)
        assertEquals("", state.camouflageSecret)
    }

    @Test
    fun `the inserted length counts a replacement once`() {
        assertEquals(1, insertedLength("hos", "host"))
        assertEquals(1, insertedLength("hxst", "host"))
        assertEquals(0, insertedLength("host", "hos"))
        assertEquals(26, insertedLength("long-existing-vpn-gateway.example.org", "https://vpn.example.org/?k"))
        assertEquals(3, insertedLength("ab", "aXYZb"))
    }

    @Test
    fun `other protocols keep the address as typed`() {
        val state = ConfigFormState(FormProtocol.VLESS, null, "x")
        state.updateAddress("https://example.com/?x")
        assertEquals("https://example.com/?x", state.address)
    }

    @Test
    fun `an IPv6 literal with a port splits at the bracket`() {
        val parts = splitPastedAddress("https://[2001:db8::1]:8443/?k")
        assertEquals(PastedAddress("2001:db8::1", 8443, null, "k"), parts)
    }

    @Test
    fun `an address with no host or a bad port is not split`() {
        assertNull(splitPastedAddress("https://:443/?k"))
        assertNull(splitPastedAddress("https://host:99999/"))
    }
}
