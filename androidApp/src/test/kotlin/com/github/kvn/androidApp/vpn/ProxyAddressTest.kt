package com.github.kvn.androidApp.vpn

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class ProxyAddressTest {
    @Test
    fun `the exclusion is a host route in the address's own family`() {
        assertEquals(32, ProxyAddress.prefixLength(InetAddress.getByName("203.0.113.5")))
        assertEquals(128, ProxyAddress.prefixLength(InetAddress.getByName("2001:db8::5")))
    }
}
