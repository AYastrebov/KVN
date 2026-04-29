package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class ByteFormatTest {
    // formatBytes — boundary cases at each magnitude
    @Test fun `formatBytes 0`() = assertEquals("0 B", formatBytes(0L))

    @Test fun `formatBytes 1`() = assertEquals("1 B", formatBytes(1L))

    @Test fun `formatBytes 999`() = assertEquals("999 B", formatBytes(999L))

    @Test fun `formatBytes 1000 is 1 KB`() = assertEquals("1.00 KB", formatBytes(1_000L))

    @Test fun `formatBytes 12 400`() = assertEquals("12.4 KB", formatBytes(12_400L))

    @Test fun `formatBytes 999 000`() = assertEquals("999 KB", formatBytes(999_000L))

    @Test fun `formatBytes 1 000 000 is 1 MB`() = assertEquals("1.00 MB", formatBytes(1_000_000L))

    @Test fun `formatBytes 287 MB`() = assertEquals("287 MB", formatBytes(287_000_000L))

    @Test fun `formatBytes 1 21 GB`() = assertEquals("1.21 GB", formatBytes(1_210_000_000L))

    @Test fun `formatBytes 3 45 TB`() = assertEquals("3.45 TB", formatBytes(3_450_000_000_000L))

    // formatRate adds a /s suffix
    @Test fun `formatRate 0`() = assertEquals("0 B/s", formatRate(0L))

    @Test fun `formatRate 1500`() = assertEquals("1.50 KB/s", formatRate(1_500L))

    @Test fun `formatRate clamps negative`() = assertEquals("0 B/s", formatRate(-42L))

    // Compact variants drop the space and one decimal
    @Test fun `formatBytesCompact 287 MB`() = assertEquals("287M", formatBytesCompact(287_000_000L))

    @Test fun `formatBytesCompact 1 2 GB`() = assertEquals("1.2G", formatBytesCompact(1_210_000_000L))

    @Test fun `formatRateCompact 23 KB s`() = assertEquals("23K/s", formatRateCompact(23_000L))

    @Test fun `formatRateCompact 1 4 MB s`() = assertEquals("1.4M/s", formatRateCompact(1_400_000L))
}
