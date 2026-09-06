package com.github.kvn.desktopApp.daemon

import kotlinx.coroutines.test.runTest
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DaemonInstallerTest {
    private val bundled: Path = Paths.get("/opt/kvn/lib/app/resources/shoesd")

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
            installer(RunOutcome.Exited(0), recorded).install()

            assertEquals(listOf(listOf("pkexec", "/opt/kvn/lib/app/resources/shoesd", "install")), recorded)
        }

    @Test
    fun aFailureCarriesTheManualCommandSoTheUserIsNotStuck() =
        runTest {
            val failure = installer(RunOutcome.TimedOut).install().exceptionOrNull()

            val message = assertNotNull(failure?.message)
            assertTrue("agent" in message, message)
            assertTrue("sudo /opt/kvn/lib/app/resources/shoesd install" in message, message)
        }

    @Test
    fun aDismissedPromptIsAFailureWithItsOwnMessage() =
        runTest {
            val failure = installer(RunOutcome.Exited(126)).install().exceptionOrNull()

            assertTrue("not authorised" in assertNotNull(failure?.message))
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
