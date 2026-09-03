package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PortHoppingTest {
    @Test
    fun hostnameWithPortHoppingIsRefused() {
        val config = parseShareLink("hysteria2://pw@example.com:20000-50000?sni=example.com")
        val error = assertFailsWith<IllegalArgumentException> { requirePortHoppingHasLiteralIp(config) }
        assertTrue("example.com" in error.message.orEmpty(), error.message)
    }

    @Test
    fun literalIpWithPortHoppingPasses() {
        val config = parseShareLink("hysteria2://pw@203.0.113.7:20000-50000?sni=example.com")
        requirePortHoppingHasLiteralIp(config)
    }

    @Test
    fun hostnameWithoutPortHoppingPasses() {
        val config = parseShareLink("hysteria2://pw@example.com:443?sni=example.com")
        requirePortHoppingHasLiteralIp(config)
    }

    @Test
    fun otherProtocolsAreIgnored() {
        val config =
            parseShareLink(
                "vless://00000000-0000-0000-0000-000000000000@example.com:443?security=tls&sni=example.com",
            )
        requirePortHoppingHasLiteralIp(config)
    }
}
