package com.github.kvn.androidApp

/**
 * The entry an uncaught exception leaves in the engine log, the one file a
 * tester can view in the app and share. Without it a crash ends the process
 * and leaves nothing behind: there is no crash reporting, by choice.
 */
object CrashLog {
    /**
     * Formats the entry for [throwable] on [thread]: a header line with [now]
     * and [versionLine], the thread's name, then the stack trace with every
     * cause. Ends with a newline, so the next engine line starts on its own.
     */
    fun format(
        thread: Thread,
        throwable: Throwable,
        versionLine: String,
        now: String,
    ): String =
        buildString {
            appendLine("=== KVN crashed at $now ===")
            appendLine(versionLine)
            appendLine("Thread: ${thread.name}")
            append(throwable.stackTraceToString())
            if (!endsWith('\n')) appendLine()
        }

    /**
     * Returns the handler to install as the process's default: it [record]s
     * the crash, then hands it to [previous], the handler that was installed
     * before, so the process ends as it would without this one and Android
     * shows its own dialog. The record is best-effort: a failure in it is
     * dropped, because the process is ending and there is nothing left to
     * tell about it.
     */
    fun handler(
        previous: Thread.UncaughtExceptionHandler?,
        record: (Thread, Throwable) -> Unit,
    ): Thread.UncaughtExceptionHandler =
        Thread.UncaughtExceptionHandler { thread, throwable ->
            runCatching { record(thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
}
