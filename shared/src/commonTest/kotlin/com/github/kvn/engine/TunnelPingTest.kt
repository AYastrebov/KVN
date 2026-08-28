package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TunnelPingTest {
    @Test
    fun queryHasTheWireShapeOfAStandardALookup() {
        val q = TunnelPing.buildDnsQuery(id = 0xABCD, name = "a.io")

        // id, flags RD, QDCOUNT=1, zero counts
        assertContentEquals(
            byteArrayOf(0xAB.toByte(), 0xCD.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0),
            q.copyOfRange(0, 12),
        )
        // 1 'a' 2 'i' 'o' 0, then QTYPE=A, QCLASS=IN
        val a = 'a'.code.toByte()
        val i = 'i'.code.toByte()
        val o = 'o'.code.toByte()
        assertContentEquals(byteArrayOf(1, a, 2, i, o, 0, 0, 1, 0, 1), q.copyOfRange(12, q.size))
        assertEquals(22, q.size)
    }

    @Test
    fun onlyAResponseWithTheSameIdCounts() {
        val reply = TunnelPing.buildDnsQuery(id = 0x1234, name = "a.io").also { it[2] = 0x81.toByte() }

        assertTrue(TunnelPing.isDnsResponseFor(reply, 0x1234))
        assertFalse(TunnelPing.isDnsResponseFor(reply, 0x1235), "another transaction's answer")
        val echoedQuery = TunnelPing.buildDnsQuery(0x1234, "a.io")
        assertFalse(TunnelPing.isDnsResponseFor(echoedQuery, 0x1234), "our own query echoed is not a reply")
        assertFalse(TunnelPing.isDnsResponseFor(byteArrayOf(0x12, 0x34), 0x1234), "truncated datagram")
    }
}
