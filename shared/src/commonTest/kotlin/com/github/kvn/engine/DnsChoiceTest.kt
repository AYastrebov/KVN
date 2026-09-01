package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DnsChoiceTest {
    @Test
    fun urlCarriesTheTypeDefaultPortWhenBlank() {
        assertEquals(
            "udp://9.9.9.10:53",
            DnsChoice.Custom(CustomDnsType.PLAIN, "9.9.9.10").shoesDnsUrl(),
        )
        assertEquals(
            "tls://9.9.9.9:853",
            DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9").shoesDnsUrl(),
        )
        assertEquals(
            "https://1.1.1.1:443/dns-query",
            DnsChoice.Custom(CustomDnsType.DOH, "1.1.1.1").shoesDnsUrl(),
        )
    }

    @Test
    fun explicitPortAndDohPathAreHonoured() {
        assertEquals(
            "https://10.0.0.53:8443/abc123",
            DnsChoice.Custom(CustomDnsType.DOH, "10.0.0.53", port = 8443, dohPath = "/abc123").shoesDnsUrl(),
        )
        assertEquals(
            "tls://9.9.9.9:1853",
            DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9", port = 1853).shoesDnsUrl(),
        )
    }

    @Test
    fun ipv6LiteralsAreBracketed() {
        assertEquals(
            "tls://[2620:fe::fe]:853",
            DnsChoice.Custom(CustomDnsType.DOT, "2620:fe::fe").shoesDnsUrl(),
        )
    }

    @Test
    fun advertisedIpsMatchWhatThePlatformsHandOut() {
        // Presets keep primary + secondary, exactly what Android/iOS advertise.
        assertEquals(
            listOf("1.1.1.1", "1.0.0.1"),
            DnsChoice.Preset(DnsProvider.Cloudflare).advertisedIps(),
        )
        // Custom has one address and no secondary.
        assertEquals(
            listOf("9.9.9.9"),
            DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9").advertisedIps(),
        )
    }

    @Test
    fun customRoundTripsThroughJson() {
        val custom =
            DnsChoice.Custom(CustomDnsType.DOH, "9.9.9.9", port = 5053, tlsName = "dns.quad9.net")
        assertEquals(custom, decodeCustomDnsOrNull(custom.encodeToJson()))
    }

    @Test
    fun garbageAndNullDecodeToNull() {
        assertNull(decodeCustomDnsOrNull(null))
        assertNull(decodeCustomDnsOrNull(""))
        assertNull(decodeCustomDnsOrNull("{not json"))
    }
}
