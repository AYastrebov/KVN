package com.github.kvn.androidApp

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CrashLogTest {
    private val thread = Thread("worker-7")
    private val crash = IllegalStateException("the crash")

    /** What the handler under test did, in order. */
    private val calls = mutableListOf<String>()

    @Test
    fun `format carries the time and version line and the thread and the trace with its causes`() {
        val withCause = IllegalStateException("the crash", IllegalArgumentException("the cause"))

        val entry =
            CrashLog.format(
                thread,
                withCause,
                versionLine = "KVN 0.4.0 (402), Android 16 (API 36)",
                now = "2026-10-31T19:05:12Z",
            )

        assertContains(entry, "2026-10-31T19:05:12Z")
        assertContains(entry, "KVN 0.4.0 (402), Android 16 (API 36)")
        assertContains(entry, "worker-7")
        assertContains(entry, "java.lang.IllegalStateException: the crash")
        withCause.stackTrace.forEach { frame -> assertContains(entry, "at $frame") }
        assertContains(entry, "Caused by: java.lang.IllegalArgumentException: the cause")
        assertTrue(entry.indexOf("the crash") < entry.indexOf("the cause"), "the cause follows the crash")
        assertTrue(entry.endsWith("\n"), "the entry ends its last line")
    }

    @Test
    fun `handler records the crash and then hands it to the previous handler`() {
        val previous = Thread.UncaughtExceptionHandler { t, e -> calls += "previous ${t.name} ${e.message}" }

        val handler = CrashLog.handler(previous) { t, e -> calls += "record ${t.name} ${e.message}" }
        handler.uncaughtException(thread, crash)

        assertEquals(listOf("record worker-7 the crash", "previous worker-7 the crash"), calls)
    }

    @Test
    fun `handler still hands the crash on when the record fails`() {
        val previous = Thread.UncaughtExceptionHandler { _, e -> calls += "previous ${e.message}" }

        val handler = CrashLog.handler(previous) { _, _ -> error("the log could not be written") }
        handler.uncaughtException(thread, crash)

        assertEquals(listOf("previous the crash"), calls)
    }

    @Test
    fun `handler without a previous handler only records`() {
        val handler = CrashLog.handler(previous = null) { _, e -> calls += "record ${e.message}" }
        handler.uncaughtException(thread, crash)

        assertEquals(listOf("record the crash"), calls)
    }
}
