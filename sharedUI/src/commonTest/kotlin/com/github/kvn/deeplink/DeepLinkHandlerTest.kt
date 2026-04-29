package com.github.kvn.deeplink

import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.parseShareLink
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class DeepLinkHandlerTest {

    @BeforeTest
    fun reset() {
        DeepLinkHandler.consume()
    }

    @AfterTest
    fun cleanup() {
        DeepLinkHandler.consume()
    }

    @Test
    fun submitExposesUrlOnPendingFlow() = runTest {
        assertNull(DeepLinkHandler.pending.value)
        DeepLinkHandler.submit("vless://uuid@host:443#tag")
        assertEquals("vless://uuid@host:443#tag", DeepLinkHandler.pending.value)
    }

    @Test
    fun consumeClearsPending() = runTest {
        DeepLinkHandler.submit("vless://uuid@host:443#tag")
        DeepLinkHandler.consume()
        assertNull(DeepLinkHandler.pending.value)
    }

    @Test
    fun secondSubmitReplacesFirst() = runTest {
        DeepLinkHandler.submit("vless://a@h:1#a")
        DeepLinkHandler.submit("vless://b@h:2#b")
        assertEquals("vless://b@h:2#b", DeepLinkHandler.pending.value)
    }

    /** End-to-end: the URL the handler receives must round-trip through parseShareLink. */
    @Test
    fun submittedVlessTlsUrlParsesIntoVlessConfig() = runTest {
        val url = "vless://00000000-0000-4000-8000-000000000001@vpn.example.net:443" +
            "?type=tcp&encryption=none&security=tls&fp=chrome" +
            "&alpn=h3%2Ch2%2Chttp%2F1.1&sni=vpn.example.net#Vless-kvn"
        DeepLinkHandler.submit(url)
        val received = DeepLinkHandler.pending.value!!
        val parsed = assertIs<VlessConfig>(parseShareLink(received))
        assertEquals("vpn.example.net", parsed.host)
        assertEquals(443, parsed.port)
        assertEquals(ServerConfig.Security.Tls, parsed.security)
        assertEquals("Vless-kvn", parsed.tag)
    }

    @Test
    fun submittedVlessRealityUrlParsesIntoVlessConfig() = runTest {
        val url = "vless://00000000-0000-4000-8000-000000000002@vps.example.com:443" +
            "?type=tcp&encryption=none&security=reality" +
            "&pbk=a3ZuLWhpc3RvcnktcGxhY2Vob2xkZXItcmVhbGl0eSE" +
            "&fp=chrome&sni=www.example.org&sid=a4&spx=%2F" +
            "&flow=xtls-rprx-vision#Vless%2BTCP%2BReality-kvn"
        DeepLinkHandler.submit(url)
        val received = DeepLinkHandler.pending.value!!
        val parsed = assertIs<VlessConfig>(parseShareLink(received))
        val sec = assertIs<ServerConfig.Security.Reality>(parsed.security)
        assertEquals("a3ZuLWhpc3RvcnktcGxhY2Vob2xkZXItcmVhbGl0eSE", sec.publicKey)
        assertEquals("a4", sec.shortId)
        assertEquals("xtls-rprx-vision", parsed.flow)
        assertEquals("chrome", parsed.fingerprint)
    }
}
