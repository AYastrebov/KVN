package com.github.kvn.desktopApp.daemon

import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ElevationTest {
    private val binary = Paths.get("/opt/kvn/lib/app/resources/shoesd")

    @Test
    fun linuxGetsPkexec() {
        assertIs<PkexecElevation>(Elevation.forOs("Linux"))
    }

    @Test
    fun macGetsOsascript() {
        assertIs<OsascriptElevation>(Elevation.forOs("Mac OS X"))
    }

    @Test
    fun pkexecPassesArgumentsAsArgvWithNoShell() {
        // The whole point of pkexec over osascript: there is no script string,
        // so there is nothing to quote and nothing to inject into.
        assertEquals(
            listOf("pkexec", "/opt/kvn/lib/app/resources/shoesd", "install"),
            PkexecElevation.command(binary),
        )
    }

    @Test
    fun aPathWithAQuoteSurvivesPkexecUnmangled() {
        val odd = Paths.get("""/tmp/we"ird/shoesd""")
        assertEquals(listOf("pkexec", """/tmp/we"ird/shoesd""", "install"), PkexecElevation.command(odd))
    }

    @Test
    fun osascriptQuotesThePathIntoItsScript() {
        val command = OsascriptElevation.command(binary)

        assertEquals("osascript", command[0])
        assertEquals("-e", command[1])
        assertTrue(command[2].startsWith("do shell script"), command[2])
        assertTrue("with administrator privileges" in command[2], command[2])
        assertTrue("/opt/kvn/lib/app/resources/shoesd" in command[2], command[2])
    }

    @Test
    fun aPathWithAQuoteCannotEscapeTheOsascriptString() {
        val command = OsascriptElevation.command(Paths.get("""/tmp/we"ird/shoesd"""))

        assertEquals(false, Regex("""[^\\]"we""").containsMatchIn(command[2]), command[2])
    }

    @Test
    fun successIsNotDescribedAsAFailure() {
        assertNull(PkexecElevation.describe(RunOutcome.Exited(0)))
        assertNull(OsascriptElevation.describe(RunOutcome.Exited(0)))
    }

    @Test
    fun aDismissedPromptSaysSo() {
        val message = assertNotNull(PkexecElevation.describe(RunOutcome.Exited(126)))
        assertTrue("not authorised" in message || "cancelled" in message, message)
    }

    @Test
    fun aTimeoutBlamesTheMissingAgentRatherThanTheUser() {
        // The spec's invisible-hang case: no polkit agent answered, so no
        // dialog was ever shown and there was nothing for the user to dismiss.
        val message = assertNotNull(PkexecElevation.describe(RunOutcome.TimedOut))
        assertTrue("agent" in message, message)
    }

    @Test
    fun anOsascriptCancelIsRecognisedByItsErrorNumber() {
        // The only thing that separates a cancel from a failed install on
        // macOS: both leave osascript at exit 1.
        val message =
            assertNotNull(
                OsascriptElevation.describe(
                    RunOutcome.Exited(1, "execution error: User canceled. (-128)"),
                ),
            )

        assertEquals("Installation was cancelled.", message)
    }

    @Test
    fun anOsascriptFailureIsNotReportedAsACancel() {
        val message =
            assertNotNull(
                OsascriptElevation.describe(
                    RunOutcome.Exited(1, "execution error: install: /usr/local/bin is read-only (1)"),
                ),
            )

        assertFalse("cancelled" in message, message)
        assertTrue("read-only" in message, message)
    }

    @Test
    fun anOsascriptFailureThatSaidNothingStillNamesTheCode() {
        val message = assertNotNull(OsascriptElevation.describe(RunOutcome.Exited(1, "")))

        assertTrue("1" in message, message)
    }

    @Test
    fun pkexecPrefersWhatTheInstallerItselfSaid() {
        val said = "Created symlink ...\nshoesd: cannot write /etc/shoesd: Read-only file system"
        val message = assertNotNull(PkexecElevation.describe(RunOutcome.Exited(3, said)))

        assertTrue("Read-only file system" in message, message)
    }

    @Test
    fun pkexecKeepsItsOwnDiagnosisForItsOwnExitCodes() {
        // 126 and 127 come from pkexec before the helper ever runs, so
        // anything on the pipe is pkexec's, not the installer's.
        val message =
            assertNotNull(PkexecElevation.describe(RunOutcome.Exited(126, "pkexec must be setuid root")))

        assertTrue("not authorised" in message, message)
    }

    @Test
    fun theManualCommandIsRunnableAsTyped() {
        assertEquals("sudo /opt/kvn/lib/app/resources/shoesd install", PkexecElevation.manualCommand(binary))
    }
}
