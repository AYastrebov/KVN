package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A value from a link or a pasted config can never write engine config of
 * its own. Every payload here is one a parser accepts today: a
 * percent-decoded password, a JSON string with an escaped line break.
 */
class ShoesYamlEscapingTest {
    /** Closes the scalar, then starts a new top-level entry — the shape of an injected inbound. */
    private val injection = "x\"\n- address: \"127.0.0.1:1080\"\n  protocol:\n    type: socks\n#"

    /** The top-level entries a config has: lines that start a sequence item at column 0. */
    private fun topLevelEntries(yaml: String): Int = yaml.lines().count { it.startsWith("- ") }

    @Test
    fun specialCharactersAreEscaped() {
        assertEquals("\"plain\"", yamlString("plain"))
        assertEquals("\"a\\\"b\"", yamlString("a\"b"))
        assertEquals("\"a\\\\b\"", yamlString("a\\b"))
        assertEquals("\"a\\nb\\rc\\td\"", yamlString("a\nb\rc\td"))
        assertEquals("\"\\u0000\\u001b\\u007f\\u2028\"", yamlString("\u0000\u001b\u007f "))
        assertEquals("\"<b 0xdeadbeef><r 8>\"", yamlString("<b 0xdeadbeef><r 8>"), "a signature is untouched")
    }

    @Test
    fun aPasswordCannotAddAnEntry() {
        val honest =
            NaiveProxyConfig(username = "u", password = "p", host = "203.0.113.7", port = 443, sni = "example.org")
        val crafted = honest.copy(password = injection)

        val expected = topLevelEntries(ShoesConfigGenerator.generate(honest, tunFd = 1))
        val yaml = ShoesConfigGenerator.generate(crafted, tunFd = 1)

        assertEquals(expected, topLevelEntries(yaml), yaml)
        assertFalse(yaml.lines().any { it.trimStart().startsWith("type: socks") }, yaml)
    }

    /** The shape of a JSON export's escaped line break in an AmneziaWG signature. */
    @Test
    fun anAmneziaSignatureCannotAddAnEntry() {
        val ini =
            listOf(
                "[Interface]",
                "PrivateKey = dGVzdC1wcml2YXRlLWtleS1ub3QtcmVhbC0wMDAwMDAwMDA=",
                "Address = 10.0.0.2/32",
                "Jc = 2",
                "[Peer]",
                "PublicKey = dGVzdC1wdWJsaWMta2V5LW5vdC1yZWFsLTAwMDAwMDAwMDA=",
                "Endpoint = 203.0.113.7:1",
            ).joinToString("\n")
        val honest = parseWireGuardConfig(ini) as AmneziaWgConfig
        val config = honest.copy(i1 = "<b 0x01>\"\n- device_fd: 123\n  #")
        val yaml = ShoesConfigGenerator.generate(config, tunFd = 1)

        assertEquals(topLevelEntries(ShoesConfigGenerator.generate(honest, tunFd = 1)), topLevelEntries(yaml), yaml)
        assertEquals(1, yaml.lines().count { it.startsWith("- device_fd") }, yaml)
        assertTrue(yaml.contains("i1: \"<b 0x01>\\\"\\n- device_fd: 123\\n  #\""), yaml)
    }
}
