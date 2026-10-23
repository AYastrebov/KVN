package com.github.kvn.component

import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WireGuardFormModelTest {
    @Suppress("LongParameterList")
    private fun input(
        s1: String = "",
        s2: String = "",
        s3: String = "",
        s4: String = "",
        jc: String = "",
        h1: String = "",
        headerProtectionKey: String = "",
        randomTrailers: Boolean = false,
    ) = WireGuardFormInput(
        name = "Peer 2",
        serverAddress = "45.153.48.240",
        port = "32949",
        privateKey = "OzYg+3Fv4lZs/0IaJgb94FpDQb2g0dQq6Rsfu+rtues=",
        peerPublicKey = "+coY5OJUFVal0OoQNw7ZR+XZMrBxl0MRAtoPr6KbKiA=",
        tunnelAddress = "10.13.14.3",
        allowedIps = "0.0.0.0/0",
        mtu = "1280",
        keepalive = "25",
        jc = jc,
        s1 = s1,
        s2 = s2,
        s3 = s3,
        s4 = s4,
        h1 = h1,
        headerProtectionKey = headerProtectionKey,
        randomTrailers = randomTrailers,
    )

    @Test
    fun `a complete input validates`() {
        assertTrue(input().validate().isEmpty())
    }

    @Test
    fun `required fields are reported`() {
        val errors = input().copy(name = "", privateKey = "", tunnelAddress = "").validate()

        assertNotNull(errors[WgField.NAME])
        assertNotNull(errors[WgField.PRIVATE_KEY])
        assertNotNull(errors[WgField.TUNNEL_ADDRESS])
    }

    @Test
    fun `a key that does not decode to 32 bytes is rejected at the field`() {
        // shoes refuses these at load: "key must be 32 bytes, got 35".
        val errors =
            input()
                .copy(privateKey = "AAAAbbbbCCCCdddd1111222233334444555566667777888=", presharedKey = "nope")
                .validate()

        assertNotNull(errors[WgField.PRIVATE_KEY])
        assertNotNull(errors[WgField.PRESHARED_KEY])
        assertNull(errors[WgField.PEER_PUBLIC_KEY])
    }

    @Test
    fun `header protection requires every padding size to hold a nonce`() {
        // AmneziaWgConfig's init throws on this; the form must catch it first
        // or Save crashes instead of showing the user what is wrong.
        val errors = input(s1 = "8", s2 = "20", s3 = "20", s4 = "20", headerProtectionKey = "key").validate()

        assertNotNull(errors[WgField.S1])
        assertNull(errors[WgField.S2])
    }

    @Test
    fun `a padding size past 16 bits is rejected at the field`() {
        // shoes parses S1-S4 as u16, as amneziawg-go and the kernel module do,
        // so 65536 fails to deserialize and takes the whole config down.
        assertTrue(input(s2 = "65535").validate().isEmpty())

        val errors = input(s2 = "65536").validate()
        assertEquals("0-65535", errors[WgField.S2])
        assertNull(errors[WgField.S1])
    }

    @Test
    fun `jc stops at the kernel module's ceiling`() {
        // amneziawg-go has no limit, so a larger Jc works against one
        // implementation and not the other; shoes refuses it by name.
        assertTrue(input(jc = "128").copy(jmin = "40", jmax = "70").validate().isEmpty())
        assertEquals("0-128", input(jc = "129").validate()[WgField.JC])
    }

    @Test
    fun `junk smaller at its maximum than its minimum is rejected`() {
        val errors = input(jc = "4").copy(jmin = "80", jmax = "70").validate()

        assertEquals("Must not exceed Jmax", errors[WgField.JMIN])
    }

    @Test
    fun `junk larger than the tunnel's own datagrams is rejected`() {
        // The ceiling is mtu + s4 + 32: a full transport packet, and no larger.
        val fits = input(jc = "4", s4 = "16").copy(mtu = "1420", jmin = "40", jmax = "1468")
        assertTrue(fits.validate().isEmpty())

        val errors = fits.copy(jmax = "1469").validate()
        assertEquals("At most 1468 at this MTU and S4", errors[WgField.JMAX])
    }

    @Test
    fun `junk sizes are not read at all with junk turned off`() {
        // shoes gates both rules on Jc, so nonsense that is never used loads.
        assertTrue(input().copy(jmin = "900", jmax = "70").validate().isEmpty())
    }

    @Test
    fun `a range is accepted where a range is allowed and rubbish is not`() {
        assertTrue(input(h1 = "205127846-255127846").validate().isEmpty())
        assertTrue(input(h1 = "1000").validate().isEmpty())
        assertNotNull(input(h1 = "not-a-range").validate()[WgField.H1])
    }

    @Test
    fun `an input with obfuscation serialises to an AmneziaWG config`() {
        val text = input(jc = "6", s1 = "49", h1 = "205127846-255127846", randomTrailers = true).toConfText()

        val parsed = assertIs<AmneziaWgConfig>(parseShareLink(text))
        assertEquals(6, parsed.jc)
        assertEquals("205127846-255127846", parsed.h1)
        assertTrue(parsed.randomTrailers)
    }

    @Test
    fun `an input with no obfuscation serialises to plain WireGuard`() {
        val parsed = assertIs<WireGuardConfig>(parseShareLink(input().toConfText()))

        assertEquals(listOf("10.13.14.3"), parsed.localAddresses)
        assertEquals(32949, parsed.port)
    }

    @Test
    fun `an existing config round-trips through the form untouched`() {
        val original = assertIs<AmneziaWgConfig>(parseShareLink(SCANNED_CONF))

        val reparsed =
            assertIs<AmneziaWgConfig>(
                parseShareLink(assertNotNull(original.toWireGuardInput()).copy(name = "Peer 2").toConfText()),
            )

        assertEquals(original, reparsed)
    }

    @Test
    fun `a non-tunnel config has no form input`() {
        assertNull(parseShareLink("vless://u@h.example.com:443?security=none#x").toWireGuardInput())
    }

    private companion object {
        /**
         * A real AmneziaWG 3.1 peer shape: ranged H1-H4, an I1 chain, header
         * protection, both 3.1 toggles, and blank I2-I3 — what failed to
         * connect before d7549f6. Keys are placeholders.
         */
        val SCANNED_CONF =
            """
            [Interface]
            Address = 10.13.14.3
            PrivateKey = OzYg+3Fv4lZs/0IaJgb94FpDQb2g0dQq6Rsfu+rtues=
            Jc = 6
            Jmin = 76
            Jmax = 236
            S1 = 49
            S2 = 57
            S3 = 37
            S4 = 27
            H1 = 205127846-255127846
            H2 = 592243917-642243917
            H3 = 1526611121-1576611121
            H4 = 1669322812-1719322812
            RandomTrailers = on
            DisableCookies = on
            I1 = <b 0xc3><b 0x08><r 8>
            I2 = 
            I3 = 
            HeaderProtectionKey = wBOw8TsjgJrfoWZHTzUDPpvKZx9gzcn/NSmYLetgR64=
            ContentPaddingAddition = 30-114
            RekeyAfterTime = 107-121
            KeepaliveTimeout = 9-14
            MaxHandshakeAttempts = 14-20

            [Peer]
            PublicKey = +coY5OJUFVal0OoQNw7ZR+XZMrBxl0MRAtoPr6KbKiA=
            PresharedKey = bscDIZExrI7+VJK0Ay8Wc1023bckBJ28bMhOfOBQXUo=
            Endpoint = 45.153.48.240:32949
            AllowedIPs = 0.0.0.0/0
            """.trimIndent()
    }

    @Test
    fun `an mtu that fragments is a hint rather than an error that blocks saving`() {
        // Amnezia's own generator pairs MTU 1420 with S4 up to 27: 1420 + 27 + 60
        // = 1507, past a 1500-byte path. shoes only warns at startup, because a
        // jumbo or sub-1500 path is the operator's to know -- so neither do we.
        val amnezia = input(s4 = "27").copy(mtu = "1420")

        assertTrue(amnezia.validate().isEmpty())
        assertNotNull(amnezia.fragmentationHint())
    }

    @Test
    fun `the hint names the wire size and the mtu that would fit`() {
        val hint = input(s4 = "27").copy(mtu = "1420").fragmentationHint()

        assertNotNull(hint)
        assertTrue(hint.contains("1507"), hint)
        assertTrue(hint.contains("1413"), hint)
    }

    @Test
    fun `an mtu that fits the path is silent`() {
        assertNull(input(s4 = "27").copy(mtu = "1413").fragmentationHint())
        assertNull(input(s4 = "12").copy(mtu = "1280").fragmentationHint())
        assertNull(input().copy(mtu = "1420").fragmentationHint())
    }

    @Test
    fun `s4 counts toward the wire size so the same mtu can go either way`() {
        assertNull(input(s4 = "20").copy(mtu = "1420").fragmentationHint())
        assertNotNull(input(s4 = "21").copy(mtu = "1420").fragmentationHint())
    }

    @Test
    fun `plain WireGuard has the same ceiling with no S4 to spend`() {
        assertNull(input().copy(mtu = "1440").fragmentationHint())
        assertNotNull(input().copy(mtu = "1441").fragmentationHint())
    }

    @Test
    fun `an unparseable mtu has no hint to give`() {
        // validate() already flags it at the field; two messages on one box
        // would be noise, and there is no number to do the arithmetic with.
        assertNull(input().copy(mtu = "wide").fragmentationHint())
        assertNull(input(s4 = "-").copy(mtu = "1420").fragmentationHint())
    }

    @Test
    fun `a blank mtu is the default and fits`() {
        assertNull(input().copy(mtu = "").fragmentationHint())
    }
}
