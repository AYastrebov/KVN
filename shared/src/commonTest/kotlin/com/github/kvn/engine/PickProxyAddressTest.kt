package com.github.kvn.engine

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Which of a name's addresses the proxy is dialled at, when the name has
 * more than one: the first that answers, so a dead A record is not the one
 * the engine is pinned to. Found on 2026-11-10 with a Keenetic router whose
 * KeenDNS name returned its own WAN address, which answered nothing, beside
 * a relay that worked; KVN took the dead one about half the time.
 */
@OptIn(ExperimentalCoroutinesApi::class) // currentTime
class PickProxyAddressTest {
    @Test
    fun `skips a dead address the resolver ranks first`() =
        runTest {
            val picked =
                pickProxyAddress(listOf("198.51.100.7", "203.0.113.42")) {
                    if (it == "203.0.113.42") true else awaitCancellation()
                }
            assertEquals("203.0.113.42", picked)
        }

    @Test
    fun `takes the first to answer and does not wait for the rest`() =
        runTest {
            val picked =
                pickProxyAddress(listOf("203.0.113.1", "203.0.113.2", "203.0.113.3")) {
                    when (it) {
                        "203.0.113.2" -> delay(50).let { true }
                        "203.0.113.3" -> delay(20).let { true }
                        else -> awaitCancellation()
                    }
                }
            assertEquals("203.0.113.3", picked)
            assertEquals(20, currentTime)
        }

    @Test
    fun `is null when no address answers`() =
        runTest {
            assertNull(pickProxyAddress(listOf("203.0.113.1", "203.0.113.2")) { false })
        }

    @Test
    fun `probes nothing for a single address`() =
        runTest {
            val probed = mutableListOf<String>()
            val picked =
                pickProxyAddress(listOf("203.0.113.1")) {
                    probed += it
                    false
                }
            assertEquals("203.0.113.1", picked)
            assertTrue(probed.isEmpty())
        }

    @Test
    fun `probes only IPv4 when the name has any`() =
        runTest {
            val probed = mutableListOf<String>()
            val picked =
                pickProxyAddress(listOf("2001:db8::1", "203.0.113.1", "203.0.113.2")) {
                    probed += it
                    it == "203.0.113.2"
                }
            assertEquals("203.0.113.2", picked)
            assertEquals(listOf("203.0.113.1", "203.0.113.2"), probed.sorted())
        }

    @Test
    fun `probes IPv6 when the name has nothing else`() =
        runTest {
            val picked = pickProxyAddress(listOf("2001:db8::1", "2001:db8::2")) { it == "2001:db8::2" }
            assertEquals("2001:db8::2", picked)
        }

    @Test
    fun `probes a repeated address once`() =
        runTest {
            val probed = mutableListOf<String>()
            val picked =
                pickProxyAddress(listOf("203.0.113.1", "203.0.113.1")) {
                    probed += it
                    true
                }
            assertEquals("203.0.113.1", picked)
            assertTrue(probed.isEmpty())
        }
}
