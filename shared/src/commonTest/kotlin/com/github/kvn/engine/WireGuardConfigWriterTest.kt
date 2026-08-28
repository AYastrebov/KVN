package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WireGuardConfigWriterTest {
    @Test
    fun `plain WireGuard round-trips`() {
        val config =
            WireGuardConfig(
                privateKey = "AAAAbbbbCCCCdddd1111222233334444555566667777888=",
                peerPublicKey = "XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=",
                presharedKey = "PPPPqqqRRRRssss0000111122223333444455556666777=",
                localAddresses = listOf("10.0.0.2/32"),
                allowedIps = listOf("0.0.0.0/0", "::/0"),
                persistentKeepalive = 25,
                mtu = 1280,
                host = "wg.example.com",
                port = 51820,
            )

        val text = writeWireGuardConfig(config)

        assertEquals(config, assertIs<WireGuardConfig>(parseWireGuardConfig(text)))
    }

    @Test
    fun `optional peer fields are omitted when unset`() {
        val config =
            WireGuardConfig(
                privateKey = "AAAAbbbbCCCCdddd1111222233334444555566667777888=",
                peerPublicKey = "XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=",
                presharedKey = null,
                localAddresses = listOf("10.0.0.2/32"),
                persistentKeepalive = null,
                host = "wg.example.com",
                port = 51820,
            )

        val text = writeWireGuardConfig(config)

        assertTrue("PresharedKey" !in text)
        assertTrue("PersistentKeepalive" !in text)
        assertNoBlankValues(text)
    }

    @Test
    fun `rejects a config that is not a tunnel`() {
        assertFailsWith<IllegalArgumentException> {
            writeWireGuardConfig(VlessConfig("uuid", "h", 443, ServerConfig.Security.None))
        }
    }

    @Test
    fun `AmneziaWG 2_0 round-trips`() {
        val config = awg(jc = 6, s1 = 49, s2 = 57, h1 = "205127846-255127846")

        assertEquals(config, assertIs<AmneziaWgConfig>(parseWireGuardConfig(writeWireGuardConfig(config))))
    }

    @Test
    fun `AmneziaWG 3_0 and 3_1 round-trip together`() {
        val config =
            awg(
                jc = 6,
                s1 = 49,
                s2 = 57,
                s3 = 37,
                s4 = 27,
                h1 = "205127846-255127846",
                i1 = "<b 0xc3><b 0x08><r 8>",
                headerProtectionKey = "wBOw8TsjgJrfoWZHTzUDPpvKZx9gzcn/NSmYLetgR64=",
                randomTrailers = true,
                disableCookies = true,
            )

        val text = writeWireGuardConfig(config)

        assertEquals(config, assertIs<AmneziaWgConfig>(parseWireGuardConfig(text)))
        assertTrue("RandomTrailers = on" in text)
        assertTrue("DisableCookies = on" in text)
    }

    @Test
    fun `unset AmneziaWG fields emit no line`() {
        val text = writeWireGuardConfig(awg(jc = 6, i1 = "<r 8>", i2 = null))

        assertNoBlankValues(text)
        assertTrue("I2" !in text, "a blank I2 is what shoes rejects as an empty CPS chain")
        assertTrue("I3" !in text)
        assertTrue("HeaderProtectionKey" !in text)
        assertTrue("S1" !in text, "a zero S is off, and off is written by omission")
        assertTrue("RandomTrailers" !in text)
    }

    @Test
    fun `an AmneziaWG config with no obfuscation writes plain WireGuard`() {
        // Intended: clearing every AmneziaWG field in the editor saves a plain
        // WireGuard entry rather than one carrying an empty obfuscation block.
        val text = writeWireGuardConfig(awg())

        assertIs<WireGuardConfig>(parseWireGuardConfig(text))
    }

    @Test
    fun `a keepalive range replaces the scalar and only one line is written`() {
        val text = writeWireGuardConfig(awg(jc = 6, persistentKeepalive = 25, persistentKeepaliveInterval = "9-14"))

        assertEquals(1, text.lines().count { it.startsWith("PersistentKeepalive") })
        assertTrue("PersistentKeepalive = 9-14" in text)
    }

    @Suppress("LongParameterList")
    private fun awg(
        jc: Int = 0,
        s1: Int = 0,
        s2: Int = 0,
        s3: Int = 0,
        s4: Int = 0,
        h1: String? = null,
        i1: String? = null,
        i2: String? = null,
        headerProtectionKey: String? = null,
        randomTrailers: Boolean = false,
        disableCookies: Boolean = false,
        persistentKeepalive: Int? = 25,
        persistentKeepaliveInterval: String? = null,
    ) = AmneziaWgConfig(
        privateKey = "AAAAbbbbCCCCdddd1111222233334444555566667777888=",
        peerPublicKey = "XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=",
        localAddresses = listOf("10.13.14.3"),
        allowedIps = listOf("0.0.0.0/0"),
        persistentKeepalive = persistentKeepalive,
        jc = jc,
        s1 = s1,
        s2 = s2,
        s3 = s3,
        s4 = s4,
        h1 = h1,
        i1 = i1,
        i2 = i2,
        headerProtectionKey = headerProtectionKey,
        randomTrailers = randomTrailers,
        disableCookies = disableCookies,
        persistentKeepaliveInterval = persistentKeepaliveInterval,
        host = "45.153.48.240",
        port = 32949,
    )

    /** No key may be written with an empty value — shoes fails the whole config on one. */
    private fun assertNoBlankValues(text: String) {
        // Base64 keys end in "=", so look at the value after the first "=" only.
        val offenders = text.lines().filter { "=" in it && it.substringAfter("=").isBlank() }
        assertTrue(offenders.isEmpty(), "blank values written: $offenders")
    }
}
