package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The document shape is the one `include/shoes.h` publishes for `shoes_get_stats`. */
class ShoesStatsTest {
    @Test
    fun parsesThePublishedShape() {
        val stats =
            parseShoesStats(
                """
                {"upload_bytes":1024,"download_bytes":2048,"active_connections":3,
                 "outbounds":[{"name":"Frankfurt","upload_bytes":900,
                               "download_bytes":1900,"active_connections":2}]}
                """.trimIndent(),
            )

        assertEquals(1024, stats?.uploadBytes)
        assertEquals(2048, stats?.downloadBytes)
        assertEquals(3, stats?.activeConnections)
        assertEquals("Frankfurt", stats?.outbounds?.single()?.name)
        assertEquals(2, stats?.outbounds?.single()?.activeConnections)
    }

    /** Before shoes_start every number is zero and outbounds is empty. */
    @Test
    fun parsesTheBeforeStartDocument() {
        val stats =
            parseShoesStats(
                """{"upload_bytes":0,"download_bytes":0,"active_connections":0,"outbounds":[]}""",
            )

        assertEquals(0, stats?.activeConnections)
        assertTrue(stats?.outbounds?.isEmpty() == true)
    }

    /**
     * shoes documents that later releases may add keys, so refusing them would
     * break on a bump that is otherwise a drop-in.
     */
    @Test
    fun ignoresKeysAFutureReleaseMayAdd() {
        val stats =
            parseShoesStats(
                """
                {"upload_bytes":5,"download_bytes":6,"active_connections":1,
                 "outbounds":[{"name":"x","upload_bytes":1,"download_bytes":2,
                               "active_connections":1,"handshake_ms":42}],
                 "some_future_key":{"nested":true}}
                """.trimIndent(),
            )

        assertEquals(5, stats?.uploadBytes)
        assertEquals("x", stats?.outbounds?.single()?.name)
    }

    /**
     * A build without `control-stats` returns null always, and so does a
     * momentary allocation failure — neither is a reason to crash, and the
     * caller must poll rather than latch.
     */
    @Test
    fun returnsNullRatherThanThrowingOnNothingToRead() {
        assertNull(parseShoesStats(null))
        assertNull(parseShoesStats(""))
        assertNull(parseShoesStats("   "))
        assertNull(parseShoesStats("not json"))
        assertNull(parseShoesStats("""{"upload_bytes":"not a number"}"""))
    }
}
