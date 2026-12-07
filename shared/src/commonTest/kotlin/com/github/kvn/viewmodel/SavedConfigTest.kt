package com.github.kvn.viewmodel

import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.encodeToJson
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SavedConfigTest {
    @Test
    fun sameUuidHostPortMatchesEvenWhenLabelDiffers() {
        val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#first")
        val b = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#second")
        assertTrue(a.isSameServerAs(b))
    }

    @Test
    fun differentUuidIsNotSameServer() {
        val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#tag")
        val b = saved("vless://bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb@example.com:443#tag")
        assertFalse(a.isSameServerAs(b))
    }

    @Test
    fun openConnectProfilesOnOneGatewayAreDistinctByAccountGroupAndPath() {
        // One ocserv commonly serves several groups, each a different tunnel.
        val base = "openconnect://alice:pw@vpn.example.org"
        assertFalse(saved("$base?group=Route%20all#a").isSameServerAs(saved("$base?group=Split#b")))
        assertFalse(saved("$base/staff#a").isSameServerAs(saved("$base#b")))
        assertFalse(saved("$base#a").isSameServerAs(saved("openconnect://bob:pw@vpn.example.org#b")))
        // The same profile under another name, or with a new password, is a duplicate.
        val renamed = saved("openconnect://alice:new@vpn.example.org?group=Split#b")
        assertTrue(saved("$base?group=Split#a").isSameServerAs(renamed))
    }

    @Test
    fun twoProtocolsOnOneEndpointAreTwoServers() {
        // A Keenetic router answers both on :443.
        val sstp = saved("sstp://alice:pw@vpn.example.org#s")
        val openConnect = saved("openconnect://alice:pw@vpn.example.org#o")
        assertFalse(openConnect.isSameServerAs(sstp))
        assertFalse(sstp.isSameServerAs(openConnect))
        // VLESS over TCP and Hysteria2 over UDP commonly share a port.
        val vless = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#v")
        assertFalse(vless.isSameServerAs(saved("hy2://pw@example.com:443#h")))
    }

    @Test
    fun hostComparisonIsCaseInsensitive() {
        val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@Example.COM:443#tag")
        val b = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#tag")
        assertTrue(a.isSameServerAs(b))
    }

    @Test
    fun differentPortIsNotSameServer() {
        val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#tag")
        val b = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:8443#tag")
        assertFalse(a.isSameServerAs(b))
    }

    @Test
    fun queryParamsDoNotAffectMatch() {
        val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443?security=tls&sni=example.com#tag")
        val b = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443?security=tls&fp=chrome#tag")
        assertTrue(a.isSameServerAs(b))
    }

    @Test
    fun unparseableUrlsFallBackToTrimmedEquality() {
        val a = saved("not-a-vless-url  ")
        val b = saved("  not-a-vless-url")
        assertTrue(a.isSameServerAs(b))
    }

    @Test
    fun unparseableDifferentUrlsAreNotSame() {
        val a = saved("foo")
        val b = saved("bar")
        assertFalse(a.isSameServerAs(b))
    }

    // --- protocolLabel ---

    @Test
    fun vlessQualifierReflectsParsedSecurity() {
        assertEquals("VLESS", saved(vless("")).protocolLabel())
        assertEquals("VLESS · TLS", saved(vless("?security=tls&sni=example.com")).protocolLabel())
        assertEquals("VLESS · XHTTP · TLS", saved(vless("?type=xhttp&security=tls")).protocolLabel())
        assertEquals(
            "VLESS · REALITY",
            saved(vless("?security=reality&pbk=$REALITY_PBK&sid=abcd")).protocolLabel(),
        )
    }

    @Test
    fun shadowsocksQualifierNamesThe2022Edition() {
        val link = "ss://" + base64("2022-blake3-aes-256-gcm:$SS_PSK") + "@example.com:8388#tag"
        assertEquals("Shadowsocks 2022", saved(link).protocolLabel())
    }

    @Test
    fun wireGuardAndAmneziaWgAreDistinguished() {
        assertEquals("WireGuard", saved(wgConf()).protocolLabel())
        assertEquals("AmneziaWG", saved(wgConf("Jc = 6", "Jmin = 76", "Jmax = 236")).protocolLabel())
    }

    // A 3.1 config whose RandomTrailers is off is byte-identical to a 3.0 one —
    // the flag defaults to off and is written by omission. So the label must
    // never claim a generation; guessing one would be wrong half the time.
    @Test
    fun amneziaWgLabelCarriesNoGenerationNumber() {
        val conf = wgConf("Jc = 6", "Jmin = 76", "Jmax = 236", "RandomTrailers = on")
        assertEquals("AmneziaWG", saved(conf).protocolLabel())
    }

    @Test
    fun unparseableAndRemovedProtocolsHaveNoLabel() {
        assertNull(saved("foo").protocolLabel())
        assertNull(saved("vmess://whatever").protocolLabel())
    }

    private fun vless(query: String) = "vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443$query#tag"

    private fun saved(
        url: String,
        id: String = url,
    ) = SavedConfig(id = id, displayName = "label", shareLink = url)

    private companion object {
        const val REALITY_PBK = "H1eNgTcfWCPyJmDbHwPHUXHu1lEHDcJtHM1BhYRfPFI"
        const val SS_PSK = "1234567890123456789012345678901234567890123="

        /**
         * [interfaceLines] land inside `[Interface]` — appending them after the
         * `[Peer]` header instead makes them peer keys, and the config parses
         * back as plain WireGuard.
         */
        fun wgConf(vararg interfaceLines: String) =
            buildString {
                appendLine("[Interface]")
                appendLine("PrivateKey = QFNOSI83RD9luNkZwr0ASqUbPtEDK6av42bgUrUZ+l0=")
                appendLine("Address = 10.13.14.2/32")
                interfaceLines.forEach { appendLine(it) }
                appendLine("[Peer]")
                appendLine("PublicKey = GLi3Az9hKTEm2GT4Jlktzy3t0nB6Abb4Svf9JlxS4Q4=")
                appendLine("Endpoint = example.com:51820")
                appendLine("AllowedIPs = 0.0.0.0/0")
            }

        @OptIn(ExperimentalEncodingApi::class)
        fun base64(value: String): String = Base64.UrlSafe.encode(value.encodeToByteArray()).trimEnd('=')
    }

    @Test
    fun aPresetNameDecodesToThatPreset() {
        assertEquals(DnsChoice.Preset(DnsProvider.Cloudflare), ConfigSnapshot(dnsProvider = "Cloudflare").dnsChoice())
    }

    @Test
    fun aCustomEntryDecodesItsJson() {
        val custom = DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9", tlsName = "dns.quad9.net")
        val snapshot = ConfigSnapshot(dnsProvider = "Custom", customDns = custom.encodeToJson())
        assertEquals(custom, snapshot.dnsChoice())
    }

    @Test
    fun anUnknownNameOrAMissingCustomBodyFallsBackToTheDefault() {
        assertEquals(DnsChoice.Default, ConfigSnapshot(dnsProvider = "NoSuchProvider").dnsChoice())
        assertEquals(DnsChoice.Default, ConfigSnapshot(dnsProvider = "Custom", customDns = null).dnsChoice())
    }

    @Test
    fun selectedConfigIsTheSelectedIdThenTheFirstThenNull() {
        val first = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#first")
        val second = saved("vless://bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb@example.com:443#second")
        assertEquals(second, ConfigSnapshot(configs = listOf(first, second), selectedId = second.id).selectedConfig())
        assertEquals(first, ConfigSnapshot(configs = listOf(first, second), selectedId = "gone").selectedConfig())
        assertNull(ConfigSnapshot().selectedConfig())
    }
}
