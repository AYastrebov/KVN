package com.github.kvn.file

import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
