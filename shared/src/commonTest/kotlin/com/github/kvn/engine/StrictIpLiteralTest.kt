package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [isStrictIpLiteral] is the DNS custom-resolver field's gate: unlike
 * [isIpLiteral] (deliberately loose for Hysteria2 authorities), it must
 * reject anything that is not actually a routable IPv4/IPv6 address —
 * including a `host:port` pasted by mistake.
 */
class StrictIpLiteralTest {
    @Test
    fun validIpv4LiteralIsAccepted() {
        assertTrue(isStrictIpLiteral("9.9.9.9"))
    }

    @Test
    fun outOfRangeOctetIsRejected() {
        assertFalse(isStrictIpLiteral("256.1.1.1"))
    }

    @Test
    fun validIpv6LiteralsAreAccepted() {
        assertTrue(isStrictIpLiteral("2620:fe::fe"))
        assertTrue(isStrictIpLiteral("::1"))
    }

    @Test
    fun v4MappedIpv6LiteralIsAccepted() {
        assertTrue(isStrictIpLiteral("::ffff:9.9.9.9"))
    }

    @Test
    fun hostPortPastedIntoTheFieldIsRejected() {
        assertFalse(isStrictIpLiteral("9.9.9.9:853"))
    }

    @Test
    fun hostnameWithPortIsRejected() {
        assertFalse(isStrictIpLiteral("dns.quad9.net:853"))
    }

    @Test
    fun bareHostnameIsRejected() {
        assertFalse(isStrictIpLiteral("dns.quad9.net"))
    }

    @Test
    fun ipv4WithExtraOctetIsRejected() {
        assertFalse(isStrictIpLiteral("9.9.9.9.9"))
    }

    @Test
    fun ipv6WithMultipleDoubleColonsIsRejected() {
        assertFalse(isStrictIpLiteral("2620:fe::fe::1"))
    }

    @Test
    fun uncompressedIpv6MustSpellOutAllEightGroups() {
        assertTrue(isStrictIpLiteral("1:2:3:4:5:6:7:8"))
        assertFalse(isStrictIpLiteral("1:2:3"))
        assertFalse(isStrictIpLiteral("1:2:3:4:5:6:7"))
        assertFalse(isStrictIpLiteral("1:2:3:4:5:6:7:8:9"))
    }

    @Test
    fun compressionMustStandForAtLeastOneGroup() {
        assertFalse(isStrictIpLiteral("1:2:3:4:5:6:7:8::"))
        assertFalse(isStrictIpLiteral("::1:2:3:4:5:6:7:8"))
        assertTrue(isStrictIpLiteral("1:2:3:4:5:6:7::"))
        assertTrue(isStrictIpLiteral("::1:2:3:4:5:6:7"))
    }

    @Test
    fun uncompressedV4MappedTailCountsAsTwoGroups() {
        assertTrue(isStrictIpLiteral("1:2:3:4:5:6:7.7.7.7"))
        assertFalse(isStrictIpLiteral("1:2:3:4:5:6:7:7.7.7.7"))
    }

    @Test
    fun dottedGroupMustBeTheLastGroup() {
        assertFalse(isStrictIpLiteral("::7.7.7.7:ffff"))
        // Last of the groups spelled out, but the `::` after it stands for more.
        assertFalse(isStrictIpLiteral("192.0.2.1::"))
        assertTrue(isStrictIpLiteral("64:ff9b::192.0.2.1"))
    }

    /** What Rust's parser, and so shoes, refuses: a sign, or a zero-padded octet. */
    @Test
    fun signedOrZeroPaddedOctetsAreRejected() {
        assertFalse(isStrictIpLiteral("203.0.113.007"))
        assertFalse(isStrictIpLiteral("+1.2.3.4"))
        assertFalse(isStrictIpLiteral("1.2.3.-0"))
        assertFalse(isStrictIpLiteral("::ffff:01.2.3.4"))
        assertTrue(isStrictIpLiteral("0.0.0.0"))
        assertTrue(isStrictIpLiteral("10.0.100.255"))
    }
}
