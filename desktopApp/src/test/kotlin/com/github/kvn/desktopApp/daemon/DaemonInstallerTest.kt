package com.github.kvn.desktopApp.daemon

import kotlinx.coroutines.test.runTest
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DaemonInstallerTest {
    private val bundled: Path = Paths.get("/opt/kvn/lib/app/resources/shoesd")

    /**
     * What the installer hands its elevation: the path resolved on *this*
     * host, once. On Windows that is `C:\opt\kvn\…`, which is the point —
     * the elevation arms only ever quote what they are given.
     */
    private val absolute: String = bundled.toAbsolutePath().toString()

    private fun installer(
        outcome: RunOutcome,
        recorded: MutableList<List<String>> = mutableListOf(),
    ) = DaemonInstaller(
        elevation = PkexecElevation,
        binary = { bundled },
        runner = { command ->
            recorded += command
            outcome
        },
    )

    @Test
    fun aSuccessfulRunSucceeds() =
        runTest {
            assertTrue(installer(RunOutcome.Exited(0)).install().isSuccess)
        }

    @Test
    fun itRunsTheElevatedCommand() =
        runTest {
            val recorded = mutableListOf<List<String>>()
            val _ = installer(RunOutcome.Exited(0), recorded).install()

            assertEquals(listOf(listOf("pkexec", absolute, "install")), recorded)
        }

    @Test
    fun aFailureCarriesTheManualCommandSoTheUserIsNotStuck() =
        runTest {
            val failure = installer(RunOutcome.TimedOut).install().exceptionOrNull()

            val message = assertNotNull(failure?.message)
            assertTrue("agent" in message, message)
            assertTrue("sudo $absolute install" in message, message)
        }

    @Test
    fun aDismissedPromptIsAFailureWithItsOwnMessage() =
        runTest {
            val failure = installer(RunOutcome.Exited(126)).install().exceptionOrNull()

            assertTrue("not authorised" in assertNotNull(failure?.message))
        }

    @Test
    fun aFailureReportsWhatTheInstallerItselfSaid() =
        runTest {
            val failure =
                installer(
                    RunOutcome.Exited(1, "shoesd: cannot write /etc/systemd/system: Read-only file system"),
                ).install().exceptionOrNull()

            assertTrue("Read-only file system" in assertNotNull(failure?.message))
        }

    /**
     * The regression this exists for: `redirectErrorStream(true)` merges the
     * child's streams into one pipe, and a child that fills that pipe's ~64
     * KiB kernel buffer blocks in `write` until somebody reads it. Nobody did,
     * so a chatty `restorecon` inside `shoesd install` hung the installer for
     * the full two-minute timeout and the user was told no authentication
     * agent had answered.
     *
     * 200k lines is comfortably past the buffer; a version without the reader
     * thread never returns from this test.
     *
     * `/bin/sh` rather than something portable because there is nothing
     * portable that reliably produces a megabyte on stdout, and this is a test
     * about a POSIX pipe. Skipped where there is no shell rather than failing
     * a Windows build over it.
     */
    @Test
    fun aChildThatOutTalksThePipeBufferDoesNotDeadlock() {
        if (!java.io.File("/bin/sh").canExecute()) return

        val outcome = runProcess(listOf("/bin/sh", "-c", "seq 1 200000; exit 7"))

        val exited = assertIs<RunOutcome.Exited>(outcome)
        assertEquals(7, exited.code)
        assertTrue(exited.output.lineSequence().count() > 200_000, "the whole stream should have been drained")
    }

    @Test
    fun withoutABundledBinaryItFailsBeforeAskingForAPassword() =
        runTest {
            val recorded = mutableListOf<List<String>>()
            val result =
                DaemonInstaller(
                    elevation = PkexecElevation,
                    binary = { null },
                    runner = { command ->
                        recorded += command
                        RunOutcome.Exited(0)
                    },
                ).install()

            assertTrue(result.isFailure)
            assertEquals(emptyList(), recorded, "no prompt should be raised with nothing to install")
        }
}
