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
        val url = "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@srv.example.com:443" +
            "?type=tcp&encryption=none&security=tls&fp=chrome" +
            "&alpn=h3%2Ch2%2Chttp%2F1.1&sni=srv.example.com#My-Server"
        DeepLinkHandler.submit(url)
        val received = DeepLinkHandler.pending.value!!
        val parsed = assertIs<VlessConfig>(parseShareLink(received))
        assertEquals("srv.example.com", parsed.host)
        assertEquals(443, parsed.port)
        assertEquals(ServerConfig.Security.Tls, parsed.security)
        assertEquals("My-Server", parsed.tag)
    }

    @Test
    fun submittedVlessRealityUrlParsesIntoVlessConfig() = runTest {
        val url = "vless://11111111-2222-3333-4444-555555555555@reality.example.com:443" +
            "?type=tcp&encryption=none&security=reality" +
            "&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "&fp=chrome&sni=www.example.org&sid=a4&spx=%2F" +
            "&flow=xtls-rprx-vision#Reality-Server"
        DeepLinkHandler.submit(url)
        val received = DeepLinkHandler.pending.value!!
        val parsed = assertIs<VlessConfig>(parseShareLink(received))
        val sec = assertIs<ServerConfig.Security.Reality>(parsed.security)
        assertEquals("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", sec.publicKey)
        assertEquals("a4", sec.shortId)
        assertEquals("xtls-rprx-vision", parsed.flow)
        assertEquals("chrome", parsed.fingerprint)
    }

    @Test
    fun dismissingAnOldPromptKeepsTheNewLink() {
        DeepLinkHandler.submit("vless://a@h:1#a")
        val displayed = DeepLinkHandler.pending.value!!
        DeepLinkHandler.submit("vless://b@h:2#b")
        DeepLinkHandler.consumeIfCurrent(displayed)
        assertEquals("vless://b@h:2#b", DeepLinkHandler.pending.value)
    }
}
