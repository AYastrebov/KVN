package com.github.kvn.component

import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CustomDnsModelTest {
    @Test
    fun validFieldsBuildTheCustomChoice() {
        val input =
            CustomDnsInput(
                type = CustomDnsType.DOT,
                ip = " 9.9.9.9 ",
                port = "",
                tlsName = "dns.quad9.net",
            )
        assertEquals(
            DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9", port = null, tlsName = "dns.quad9.net"),
            input.toCustomOrNull(),
        )
    }

    @Test
    fun hostnameInTheIpFieldIsRejected() {
        assertNull(CustomDnsInput(type = CustomDnsType.DOH, ip = "dns.nextdns.io").toCustomOrNull())
    }

    @Test
    fun ipWithPortPastedIntoTheIpFieldIsRejected() {
        assertNull(CustomDnsInput(type = CustomDnsType.DOT, ip = "9.9.9.9:853").toCustomOrNull())
    }

    @Test
    fun hostnameWithPortPastedIntoTheIpFieldIsRejected() {
        assertNull(CustomDnsInput(type = CustomDnsType.DOT, ip = "dns.quad9.net:853").toCustomOrNull())
    }

    @Test
    fun portMustBeInRange() {
        val base = CustomDnsInput(type = CustomDnsType.PLAIN, ip = "10.0.0.53")
        assertEquals(5353, base.copy(port = "5353").toCustomOrNull()?.port)
        assertNull(base.copy(port = "0").toCustomOrNull())
        assertNull(base.copy(port = "65536").toCustomOrNull())
        assertNull(base.copy(port = "abc").toCustomOrNull())
    }

    @Test
    fun dohPathMustStartWithSlash() {
        val base = CustomDnsInput(type = CustomDnsType.DOH, ip = "1.1.1.1")
        assertEquals("/abc123", base.copy(dohPath = "/abc123").toCustomOrNull()?.dohPath)
        assertNull(base.copy(dohPath = "abc123").toCustomOrNull())
    }

    @Test
    fun blankTlsNameBecomesNullAndPlainDropsTlsFields() {
        val dot = CustomDnsInput(type = CustomDnsType.DOT, ip = "9.9.9.9", tlsName = "  ")
        assertNull(dot.toCustomOrNull()?.tlsName)

        // A plain resolver carries no TLS name even if the field held one
        // from a previous type selection.
        val plain = CustomDnsInput(type = CustomDnsType.PLAIN, ip = "10.0.0.53", tlsName = "left.over")
        assertNull(plain.toCustomOrNull()?.tlsName)
    }

    @Test
    fun tlsNameWithYamlHostileCharactersIsRejected() {
        val base = CustomDnsInput(type = CustomDnsType.DOT, ip = "9.9.9.9")
        assertNull(base.copy(tlsName = "dns.quad9.net\"").toCustomOrNull())
        assertNull(base.copy(tlsName = "dns\\quad9.net").toCustomOrNull())
        assertNull(base.copy(tlsName = "dns quad9.net").toCustomOrNull())
    }

    @Test
    fun dohPathWithYamlHostileCharactersIsRejected() {
        val base = CustomDnsInput(type = CustomDnsType.DOH, ip = "1.1.1.1")
        assertNull(base.copy(dohPath = "/dns\"query").toCustomOrNull())
        assertNull(base.copy(dohPath = "/dns\\query").toCustomOrNull())
        assertNull(base.copy(dohPath = "/dns query").toCustomOrNull())
    }

    @Test
    fun inputRoundTripsFromAnExistingCustom() {
        val custom = DnsChoice.Custom(CustomDnsType.DOH, "1.1.1.1", port = 8443, dohPath = "/dns")
        assertEquals(custom, CustomDnsInput.fromCustom(custom).toCustomOrNull())
    }
}
