package com.github.kvn.component

import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.OuterServer
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.outerServer
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val KEY = "KioqKioqKioqKioqKioqKioqKioqKioqKioqKioqKio="
private const val LINK = "vless://11111111-2222-4333-8444-555555555555@192.0.2.9:443?security=tls&sni=a.example.com#A"

class WireGuardOuterServerTest {
    private val outer = OuterServer.parse(LINK)

    private val addresses = listOf("10.8.0.2/32")

    private val tunnels: List<ServerConfig> =
        listOf(
            WireGuardConfig(KEY, KEY, localAddresses = addresses, outer = outer, host = "h", port = 1),
            AmneziaWgConfig(KEY, KEY, localAddresses = addresses, jc = 1, outer = outer, host = "h", port = 1),
        )

    private fun ServerConfig.form() = checkNotNull(toWireGuardInput()).copy(name = "n")

    @Test
    fun editingKeepsTheOuterServer() {
        tunnels.forEach { assertEquals(it, parseShareLink(it.form().toConfText())) }
    }

    @Test
    fun clearingTheFieldRemovesIt() {
        tunnels.forEach { assertNull(parseShareLink(it.form().copy(outerServer = " ").toConfText()).outerServer) }
    }

    @Test
    fun aLinkTheTunnelCannotGoThroughHoldsSave() {
        val form = tunnels.first().form()
        assertTrue(form.validate().isEmpty())
        listOf("nonsense", "naive+https://user:pass@example.com:443#N").forEach {
            assertEquals(setOf(WgField.OUTER_SERVER), form.copy(outerServer = it).validate().keys)
        }
    }
}
