package com.github.kvn.file

import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigFileTextTest {
    @Test
    fun theNameIsTheFileNameWithoutItsExtension() {
        assertEquals("wg0", configName("wg0.conf"))
        assertEquals("office.nl", configName("office.nl.conf"))
        assertEquals("peer", configName("peer"))
    }

    @Test
    fun aNameThatIsOnlyAnExtensionStays() {
        assertEquals(".conf", configName(".conf"))
    }

    @Test
    fun noFileNameGivesNoName() {
        assertNull(configName(null))
        assertNull(configName(""))
    }

    /**
     * Windows Notepad saved UTF-8 with a byte-order mark for years. The parser
     * looks for `[Interface]` at the very start, so the mark has to go.
     */
    @Test
    fun aByteOrderMarkIsDropped() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + CONF.encodeToByteArray()

        val text = configText(bytes)

        assertEquals(CONF, text)
        assertEquals("vpn.example.com", parseShareLink(text).host)
    }

    /**
     * The single-server parser would save the first link and fold the second
     * into its name, so a list of links must be caught before it.
     */
    @Test
    fun twoLinksAreSeveralServers() {
        assertTrue(holdsSeveralServers("vless://a@one.example.com:443#one\nvless://b@two.example.com:443#two"))
        assertTrue(holdsSeveralServers("hy2://a@one.example.com:443 ss://YWVzOmI@two.example.com:8388"))
    }

    @Test
    fun oneLinkIsOneServer() {
        assertFalse(holdsSeveralServers("  vless://a@one.example.com:443?security=reality#one\n"))
        assertFalse(holdsSeveralServers("naive+https://user:pass@one.example.com:443#n"))
    }

    @Test
    fun anAmneziaKeyWrappedAcrossLinesIsOneServer() {
        assertFalse(holdsSeveralServers("vpn://AAADRnicfZJhb9owEIb_ysnq\nR0jjANMULZMioIwWWAoTWYsr#name\n"))
    }

    /** A URL as a link's name or in a query value belongs to that link. */
    @Test
    fun aUrlInsideALinkIsNotAnotherServer() {
        val link = "vless://a@one.example.com:443?spx=https://x.example#https://support.example.com"
        assertFalse(holdsSeveralServers(link))
    }

    @Test
    fun aConfHeadedBySemicolonCommentsWithUrlsIsOneServer() {
        assertFalse(holdsSeveralServers("; from https://panel.example and https://mirror.example\n$CONF"))
    }

    @Test
    fun twoPeerSectionsAreSeveralServers() {
        val twoPeers = CONF + "\n\n[Peer]\nPublicKey = YYYY\nEndpoint = two.example.com:51820\n"
        assertTrue(holdsSeveralServers(twoPeers))
        assertTrue(holdsSeveralServers("# exported\n$twoPeers"))
    }

    /** An INI or JSON config spans many lines and is still one server. */
    @Test
    fun aConfigFileIsOneServer() {
        assertFalse(holdsSeveralServers(CONF))
        val json = """{"type": "awg", "note": "see https://example.com and http://example.org"}"""
        assertFalse(holdsSeveralServers(json))
    }

    /**
     * A file of blank lines up to the size limit: a pattern that let blank
     * lines be rescanned from every position took quadratic time over this.
     */
    @Test
    fun aFileOfBlankLinesIsCheckedInOnePass() {
        val padded = "[Interface]" + "\n".repeat(MAX_CONFIG_FILE_BYTES) + "x"
        assertFalse(holdsSeveralServers(padded))
    }

    private companion object {
        // Fake keys: the same 44 characters a real key has, none of it a key.
        val CONF =
            """
            [Interface]
            PrivateKey = AAAAaaaaBBBBbbbbCCCCccccDDDDddddEEEEeeee000=
            Address = 10.8.0.2/32

            [Peer]
            PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
            Endpoint = vpn.example.com:51820
            AllowedIPs = 0.0.0.0/0
            """.trimIndent()
    }
}
