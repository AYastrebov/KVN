package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WireGuardConfigTest {
    @Test
    fun `parse standard WireGuard config`() {
        val config =
            """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.0.0.2/32
            DNS = 1.1.1.1
            MTU = 1280

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            PresharedKey = PPPPqqqRRRRssss0000111122223333444455556666777=
            Endpoint = wg.example.com:51820
            AllowedIPs = 0.0.0.0/0, ::/0
            PersistentKeepalive = 25
            """.trimIndent()

        val parsed = assertIs<WireGuardConfig>(parseWireGuardConfig(config, tag = "My WG"))
        assertEquals("AAAAbbbbCCCCdddd1111222233334444555566667777888=", parsed.privateKey)
        assertEquals("XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=", parsed.peerPublicKey)
        assertEquals("PPPPqqqRRRRssss0000111122223333444455556666777=", parsed.presharedKey)
        assertEquals(listOf("10.0.0.2/32"), parsed.localAddresses)
        assertEquals(listOf("0.0.0.0/0", "::/0"), parsed.allowedIps)
        assertEquals(25, parsed.persistentKeepalive)
        assertEquals(1280, parsed.mtu)
        assertEquals("wg.example.com", parsed.host)
        assertEquals(51820, parsed.port)
        assertEquals("My WG", parsed.tag)
    }

    @Test
    fun `parse AmneziaWG config with H1-H4 params`() {
        val config =
            """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.8.0.2/32
            MTU = 1280
            Jc = 4
            Jmin = 64
            Jmax = 256
            S1 = 32
            S2 = 32
            H1 = 1000000-1000999
            H2 = 1001000-1001999
            H3 = 1002000-1002999
            H4 = 1003000-1003999

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = awg.example.com:51820
            AllowedIPs = 0.0.0.0/0
            """.trimIndent()

        val parsed = assertIs<AmneziaWgConfig>(parseWireGuardConfig(config))
        assertEquals("AAAAbbbbCCCCdddd1111222233334444555566667777888=", parsed.privateKey)
        assertEquals("awg.example.com", parsed.host)
        assertEquals(51820, parsed.port)
        assertEquals(4, parsed.jc)
        assertEquals(64, parsed.jmin)
        assertEquals(256, parsed.jmax)
        assertEquals(32, parsed.s1)
        assertEquals(32, parsed.s2)
        assertEquals(0, parsed.s3)
        assertEquals(0, parsed.s4)
        assertEquals("1000000-1000999", parsed.h1)
        assertEquals("1001000-1001999", parsed.h2)
        assertEquals("1002000-1002999", parsed.h3)
        assertEquals("1003000-1003999", parsed.h4)
    }

    @Test
    fun `parse WireGuard config without optional fields`() {
        val config =
            """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.0.0.2/32

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = 1.2.3.4:51820
            """.trimIndent()

        val parsed = assertIs<WireGuardConfig>(parseWireGuardConfig(config))
        assertNull(parsed.presharedKey)
        assertNull(parsed.persistentKeepalive)
        assertEquals(1280, parsed.mtu)
        assertEquals(listOf("0.0.0.0/0", "::/0"), parsed.allowedIps)
        assertEquals("1.2.3.4", parsed.host)
    }

    /** Merged, one peer's endpoint would go out with another's keys. */
    @Test
    fun `a second Peer section is refused`() {
        val conf =
            """
            [Interface]
            PrivateKey = AAAAaaaaBBBBbbbbCCCCccccDDDDddddEEEEeeee000=
            Address = 10.8.0.2/32

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = one.example.com:51820

            [Peer]
            PublicKey = YYYYzzzzAAAA1111bbbbCCCCddddEEEEffffGGGG2222333=
            PresharedKey = ZZZZaaaaBBBB2222ccccDDDDeeeeFFFFggggHHHH3333444=
            Endpoint = two.example.com:51820
            """.trimIndent()
        val error = assertFailsWith<IllegalArgumentException> { parseWireGuardConfig(conf) }
        assertEquals(MORE_THAN_ONE_PEER, error.message)
    }

    @Test
    fun `WireGuard config detected via parseShareLink`() {
        val config =
            """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.0.0.2/32

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = wg.example.com:51820
            """.trimIndent()

        val parsed = parseShareLink(config)
        assertIs<WireGuardConfig>(parsed)
    }

    @Test
    fun `WireGuard YAML output contains all fields`() {
        val config =
            WireGuardConfig(
                privateKey = "PRIVATE_KEY",
                peerPublicKey = "PUBLIC_KEY",
                presharedKey = "PSK",
                localAddresses = listOf("10.0.0.2/32"),
                allowedIps = listOf("0.0.0.0/0", "::/0"),
                persistentKeepalive = 25,
                mtu = 1280,
                host = "wg.example.com",
                port = 51820,
            )
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 42)
        assertTrue("type: wireguard" in yaml)
        assertTrue("private_key: \"PRIVATE_KEY\"" in yaml)
        assertTrue(" public_key: \"PUBLIC_KEY\"" in yaml)
        assertTrue("pre_shared_key: \"PSK\"" in yaml)
        assertTrue(" addresses:\n            - \"10.0.0.2/32\"\n" in yaml)
        assertTrue("persistent_keepalive: 25" in yaml)
        assertTrue("mtu: 1280" in yaml)
        assertTrue("wg.example.com:51820" in yaml)
    }

    @Test
    fun `AmneziaWG YAML output is WireGuard with an amnezia section`() {
        val config =
            AmneziaWgConfig(
                privateKey = "PRIVATE_KEY",
                peerPublicKey = "PUBLIC_KEY",
                localAddresses = listOf("10.8.0.2/32"),
                mtu = 1280,
                jc = 4,
                jmin = 64,
                jmax = 256,
                s1 = 32,
                s2 = 32,
                s3 = 16,
                s4 = 16,
                h1 = "1000000-1000999",
                h2 = "1001000-1001999",
                h3 = "1002000-1002999",
                h4 = "1003000-1003999",
                host = "awg.example.com",
                port = 51820,
            )
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 42)
        assertTrue("type: wireguard" in yaml)
        assertTrue(" amnezia:\n            jc: 4\n" in yaml)
        assertTrue("jc: 4" in yaml)
        assertTrue("jmin: 64" in yaml)
        assertTrue("jmax: 256" in yaml)
        assertTrue("h1: \"1000000-1000999\"" in yaml)
        assertTrue("h2: \"1001000-1001999\"" in yaml)
    }

    @Test
    fun `multi-value address lists emit a real YAML sequence`() {
        val config =
            WireGuardConfig(
                privateKey = "PRIVATE_KEY",
                peerPublicKey = "PUBLIC_KEY",
                localAddresses = listOf("10.0.0.2/32", "fd00::2/128"),
                allowedIps = listOf("0.0.0.0/0", "::/0"),
                host = "wg.example.com",
                port = 51820,
            )
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 42)

        // shoes' `Vec<String>` takes a block sequence only.
        // The key name must never leak onto the item lines — YAML that does
        // that fails to parse before shoes sees a single field.
        assertTrue(
            " addresses:\n            - \"10.0.0.2/32\"\n            - \"fd00::2/128\"\n" in yaml,
            "addresses is not a valid YAML sequence:\n$yaml",
        )
        assertTrue(
            "allowed_ips:\n            - \"0.0.0.0/0\"\n            - \"::/0\"\n" in yaml,
            "allowed_ips is not a valid YAML sequence:\n$yaml",
        )
    }

    @Test
    fun `AmneziaWG multi-value address lists emit a real YAML sequence`() {
        val config =
            AmneziaWgConfig(
                privateKey = "PRIVATE_KEY",
                peerPublicKey = "PUBLIC_KEY",
                localAddresses = listOf("10.8.0.2/32"),
                allowedIps = listOf("0.0.0.0/0", "::/0"),
                jc = 4,
                jmin = 64,
                jmax = 256,
                s1 = 32,
                s2 = 32,
                s3 = 16,
                s4 = 16,
                h1 = "1000000",
                h2 = "1001000",
                h3 = "1002000",
                h4 = "1003000",
                host = "awg.example.com",
                port = 51820,
            )
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 42)
        assertTrue(
            "allowed_ips:\n            - \"0.0.0.0/0\"\n            - \"::/0\"\n" in yaml,
            "allowed_ips is not a valid YAML sequence:\n$yaml",
        )
        assertFalse("allowed_ips  -" in yaml, "key name leaked onto the sequence items:\n$yaml")
    }

    // ---- What shoes refuses the whole config over ----

    @Test
    fun `an MTU outside what shoes takes is brought into range`() {
        listOf(576 to 1280, 1280 to 1280, 1376 to 1376, 1420 to 1420, 1500 to 1420).forEach { (mtu, written) ->
            val plain =
                WireGuardConfig(
                    privateKey = "PRIVATE_KEY",
                    peerPublicKey = "PUBLIC_KEY",
                    localAddresses = listOf("10.0.0.2/32"),
                    mtu = mtu,
                    host = "wg.example.com",
                    port = 51820,
                )
            val amnezia =
                AmneziaWgConfig(
                    privateKey = "PRIVATE_KEY",
                    peerPublicKey = "PUBLIC_KEY",
                    localAddresses = listOf("10.0.0.2/32"),
                    mtu = mtu,
                    host = "wg.example.com",
                    port = 51820,
                )
            listOf(plain, amnezia).forEach {
                val yaml = ShoesConfigGenerator.generate(it, tunFd = 42)
                assertTrue("          mtu: $written\n" in yaml, "mtu $mtu should be written as $written:\n$yaml")
            }
        }
    }

    @Test
    fun `only the first local address of each family is written`() {
        val config =
            WireGuardConfig(
                privateKey = "PRIVATE_KEY",
                peerPublicKey = "PUBLIC_KEY",
                localAddresses = listOf("10.0.0.2/32", "10.0.1.2/32", "fd00::2/128", "fd00::3/128"),
                host = "wg.example.com",
                port = 51820,
            )
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 42)
        assertTrue(
            " addresses:\n            - \"10.0.0.2/32\"\n            - \"fd00::2/128\"\n          allowed_ips:" in yaml,
            yaml,
        )
    }

    // ---- AmneziaWG 3.0 ----

    @Test
    fun `parse AmneziaWG 3_0 config with every extended parameter`() {
        val config =
            """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.8.0.2/32
            MTU = 1280
            Jc = 4
            Jmin = 64
            Jmax = 256
            S1 = 32
            S2 = 32
            S3 = 16
            S4 = 16
            H1 = 1000000-1000999
            H2 = 1001000-1001999
            H3 = 1002000-1002999
            H4 = 1003000-1003999
            I1 = <b 0xf1>
            I2 = <b 0xf2>
            I3 = <b 0xf3>
            I4 = <b 0xf4>
            I5 = <b 0xf5>
            HeaderProtectionKey = ERERERERERERERERERERERERERERERERERERERERERE=
            ContentPaddingAddition = 0-64
            RekeyAfterTime = 110-130
            RekeyTimeout = 5
            RejectAfterTime = 170-190
            KeepaliveTimeout = 8-12
            MaxHandshakeAttempts = 18-20

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = awg3.example.com:51820
            AllowedIPs = 0.0.0.0/0, ::/0
            PersistentKeepalive = 20-30
            """.trimIndent()

        val parsed = assertIs<AmneziaWgConfig>(parseWireGuardConfig(config))
        assertEquals("<b 0xf1>", parsed.i1)
        assertEquals("<b 0xf5>", parsed.i5)
        assertEquals("ERERERERERERERERERERERERERERERERERERERERERE=", parsed.headerProtectionKey)
        assertEquals("0-64", parsed.contentPaddingAddition)
        assertEquals("110-130", parsed.rekeyAfterTime)
        assertEquals("5", parsed.rekeyTimeout)
        assertEquals("170-190", parsed.rejectAfterTime)
        assertEquals("8-12", parsed.keepaliveTimeout)
        assertEquals("18-20", parsed.maxHandshakeAttempts)
        // A range keepalive is a 3.0 field, not the scalar one.
        assertEquals("20-30", parsed.persistentKeepaliveInterval)
        assertNull(parsed.persistentKeepalive)

        val yaml = ShoesConfigGenerator.generate(parsed, tunFd = 42)
        listOf(
            "i1: \"<b 0xf1>\"",
            "i5: \"<b 0xf5>\"",
            "header_protection_key: \"ERERERERERERERERERERERERERERERERERERERERERE=\"",
            "content_padding_addition: \"0-64\"",
            "rekey_after_time: \"110-130\"",
            "rekey_timeout: \"5\"",
            "reject_after_time: \"170-190\"",
            "keepalive_timeout: \"8-12\"",
            "max_handshake_attempts: \"18-20\"",
            // shoes takes one number, so the range is written as its lower bound.
            "persistent_keepalive: 20\n",
        ).forEach { assertTrue(it in yaml, "missing $it in:\n$yaml") }
        assertFalse("persistent_keepalive_interval" in yaml, "a field shoes refuses:\n$yaml")
    }

    @Test
    fun `AmneziaWG detected without H1-H4 when other parameters shape the wire`() {
        // shoes uses WireGuard's 1/2/3/4 when H1-H4 are omitted, but the config is
        // still AmneziaWG — treating it as plain WireGuard could not connect.
        val config =
            """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.8.0.2/32
            Jc = 4
            Jmin = 64
            Jmax = 256

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = awg.example.com:51820
            """.trimIndent()

        val parsed = assertIs<AmneziaWgConfig>(parseWireGuardConfig(config))
        assertNull(parsed.h1)
        // An unset header must be omitted, not emitted empty — shoes rejects h1: "".
        assertFalse("h1:" in ShoesConfigGenerator.generate(parsed, tunFd = 42))
    }

    @Test
    fun `header protection key requires S1-S4 of at least 12`() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                AmneziaWgConfig(
                    privateKey = "priv",
                    peerPublicKey = "pub",
                    localAddresses = listOf("10.8.0.2/32"),
                    s1 = 32,
                    s2 = 32,
                    s3 = 8, // too short to carry the 12-byte ChaCha20 nonce
                    s4 = 16,
                    headerProtectionKey = "ERERERERERERERERERERERERERERERERERERERERERE=",
                    host = "h",
                    port = 51820,
                )
            }
        assertTrue("S1-S4" in error.message.orEmpty())
    }

    private fun awgConf(vararg extraInterfaceLines: String) =
        """
        [Interface]
        PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
        Address = 10.8.0.2/32
        Jc = 4
        ${extraInterfaceLines.joinToString("\n        ")}

        [Peer]
        PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
        Endpoint = awg.example.com:51820
        """.trimIndent()

    @Test
    fun `parses the AmneziaWG 3_1 flags`() {
        val config =
            parseWireGuardConfig(
                awgConf("RandomTrailers = on", "DisableCookies = on"),
            ) as AmneziaWgConfig

        assertTrue(config.randomTrailers)
        assertTrue(config.disableCookies)
    }

    @Test
    fun `treats absent and off AmneziaWG 3_1 flags as off`() {
        val absent = parseWireGuardConfig(awgConf()) as AmneziaWgConfig
        assertFalse(absent.randomTrailers)
        assertFalse(absent.disableCookies)

        val off =
            parseWireGuardConfig(
                awgConf("RandomTrailers = off", "DisableCookies = false"),
            ) as AmneziaWgConfig
        assertFalse(off.randomTrailers)
        assertFalse(off.disableCookies)
    }

    /**
     * shoes defaults both to off, and a tunnel that sets neither is
     * byte-identical to one from before 3.1 existed — so off is written by
     * saying nothing, and emitting `false` would be a change, not a no-op.
     */
    @Test
    fun `AmneziaWG 3_1 flags reach the YAML only when on`() {
        val on =
            ShoesConfigGenerator.generate(
                parseWireGuardConfig(awgConf("RandomTrailers = on", "DisableCookies = on")),
                tunFd = 42,
            )
        assertTrue("random_trailers: true" in on)
        assertTrue("disable_cookies: true" in on)

        val off = ShoesConfigGenerator.generate(parseWireGuardConfig(awgConf()), tunFd = 42)
        assertFalse("random_trailers" in off)
        assertFalse("disable_cookies" in off)
    }

    /**
     * A `.conf` carrying only a 3.1 key is still an AmneziaWG config; routing
     * it to plain WireGuard would drop the setting without saying so.
     */
    @Test
    fun `detects AmneziaWG from a 3_1 key alone`() {
        val config =
            """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.8.0.2/32
            RandomTrailers = on

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = awg.example.com:51820
            """.trimIndent()

        val parsed = parseWireGuardConfig(config)
        assertTrue(parsed is AmneziaWgConfig)
        assertTrue(parsed.randomTrailers)
    }

    /**
     * Falling back to off would be indistinguishable from a server that never
     * answers, so an unreadable value has to say so.
     */
    @Test
    fun `rejects an AmneziaWG 3_1 flag that is neither on nor off`() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                parseWireGuardConfig(awgConf("RandomTrailers = 10-20"))
            }
        assertTrue("RandomTrailers" in error.message.orEmpty())
    }

    @Test
    fun `blank Amnezia parameters are read as unset`() {
        // amneziawg-tools writes every I-parameter it knows, so a config that
        // uses only I1 still carries I2-I5 with nothing after the `=`.
        val config =
            """
            [Interface]
            PrivateKey = AAAAbbbbCCCCdddd1111222233334444555566667777888=
            Address = 10.13.14.3
            Jc = 6
            I1 = <b 0xc3><r 8>
            I2 = 
            I3 = 
            I4 = 
            I5 = 
            HeaderProtectionKey = 
            ContentPaddingAddition = 

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = 45.153.48.240:32949
            AllowedIPs = 0.0.0.0/0
            PersistentKeepalive = 
            """.trimIndent()

        val parsed = assertIs<AmneziaWgConfig>(parseWireGuardConfig(config))
        assertEquals("<b 0xc3><r 8>", parsed.i1)
        assertNull(parsed.i2)
        assertNull(parsed.i3)
        assertNull(parsed.i4)
        assertNull(parsed.i5)
        assertNull(parsed.headerProtectionKey)
        assertNull(parsed.contentPaddingAddition)
        assertNull(parsed.persistentKeepaliveInterval)
    }

    @Test
    fun `blank Amnezia parameters are never emitted`() {
        // shoes parses each of these rather than passing it through, and
        // rejects the empty string with "invalid CPS chain: empty chain" --
        // which fails the whole config, not just the one field.
        val config =
            AmneziaWgConfig(
                privateKey = "AAAAbbbbCCCCdddd1111222233334444555566667777888=",
                peerPublicKey = "XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=",
                localAddresses = listOf("10.13.14.3"),
                i1 = "<b 0xc3><r 8>",
                i2 = "",
                i3 = "",
                h1 = "",
                headerProtectionKey = "",
                persistentKeepaliveInterval = "",
                host = "45.153.48.240",
                port = 32949,
            )

        val yaml = ShoesConfigGenerator.generate(config, tunFd = 7)
        assertTrue("i1: \"<b 0xc3><r 8>\"" in yaml)
        assertFalse("i2:" in yaml)
        assertFalse("i3:" in yaml)
        assertFalse("h1:" in yaml)
        assertFalse("header_protection_key:" in yaml)
        assertTrue("persistent_keepalive: 25\n" in yaml, "a blank range must leave the keepalive alone")
    }
}
