package com.github.kvn.component

import com.github.kvn.engine.Hysteria2Config
import com.github.kvn.engine.MieruConfig
import com.github.kvn.engine.NaiveProxyConfig
import com.github.kvn.engine.OpenConnectConfig
import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class ConfigFormStateTest {
    @Test
    fun hysteria2SeedsAndRoundTripsPortHoppingAndInsecure() {
        // The loss happened in seeding: the state never read these fields, so
        // toInput() rebuilt the config without them.
        val config =
            Hysteria2Config(
                password = "p",
                host = "203.0.113.7",
                port = 20000,
                verify = false,
                portHopping = "20000-50000",
            )

        val state = ConfigFormState(FormProtocol.HYSTERIA2, config, "HY2")
        val reparsed = assertIs<Hysteria2Config>(parseShareLink(state.toInput().toShareLink()))

        assertEquals("20000-50000", reparsed.portHopping)
        assertFalse(reparsed.verify)
    }

    @Test
    fun naiveProxySeedsAndRoundTrips() {
        val config = NaiveProxyConfig(username = "alice", password = "pw", host = "example.com", port = 443)

        val state = ConfigFormState(FormProtocol.NAIVEPROXY, config, "Naive")
        val reparsed = assertIs<NaiveProxyConfig>(parseShareLink(state.toInput().toShareLink()))

        assertEquals("alice", reparsed.username)
        assertEquals("pw", reparsed.password)
    }

    @Test
    fun mieruSeedsAndRoundTrips() {
        val config = MieruConfig(username = "bob", password = "pw", host = "example.com", port = 2027)

        val state = ConfigFormState(FormProtocol.MIERU, config, "Mieru")
        val reparsed = assertIs<MieruConfig>(parseShareLink(state.toInput().toShareLink()))

        assertEquals("bob", reparsed.username)
        assertEquals(2027, reparsed.port)
    }

    @Test
    fun sstpSeedsAndRoundTrips() {
        val config =
            SstpConfig(
                username = "alice",
                password = "pw",
                host = "vpn.example.org",
                sni = "office.example.org",
                certificatePins = listOf("ab".repeat(32), "cd".repeat(32)),
                camouflageSecret = "0123abcd",
                allowPap = true,
            )

        val state = ConfigFormState(FormProtocol.SSTP, config, "Office")
        val reparsed = assertIs<SstpConfig>(parseShareLink(state.toInput().toShareLink()))

        assertEquals(config.copy(tag = "Office"), reparsed)
    }

    @Test
    fun openConnectSeedsAndRoundTrips() {
        val config =
            OpenConnectConfig(
                username = "alice",
                password = "pw",
                host = "vpn.example.org",
                group = "Route all",
                path = "/staff",
                sni = "office.example.org",
                certificatePins = listOf("ab".repeat(32)),
                camouflageSecret = "0123abcd",
            )

        val state = ConfigFormState(FormProtocol.OPENCONNECT, config, "Office")
        val reparsed = assertIs<OpenConnectConfig>(parseShareLink(state.toInput().toShareLink()))

        assertEquals(config.copy(tag = "Office"), reparsed)
        // The default path seeds an empty field, not "/".
        assertEquals("", ConfigFormState(FormProtocol.OPENCONNECT, config.copy(path = "/"), "O").ocPath)
    }
}
