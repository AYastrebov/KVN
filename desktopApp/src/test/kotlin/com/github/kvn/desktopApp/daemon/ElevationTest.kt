package com.github.kvn.desktopApp.daemon

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ElevationTest {
    private val binary = "/opt/kvn/lib/app/resources/shoesd"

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
        val odd = """/tmp/we"ird/shoesd"""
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
        val command = OsascriptElevation.command("""/tmp/we"ird/shoesd""")

        assertEquals(false, Regex("""[^\\]"we""").containsMatchIn(command[2]), command[2])
    }

    @Test
    fun aScriptPathWithSpacesAndAQuoteIsQuotedForBothLayers() {
        val argv = listOf("/bin/sh", "/Users/a/My Apps/KVN's.app/Contents/app/resources/uninstall.sh", "--system")
        val shell =
            """'/bin/sh' '/Users/a/My Apps/KVN'\''s.app/Contents/app/resources/uninstall.sh' '--system'"""

        val last = OsascriptElevation.commandFor(argv).last()

        val prefix = "do shell script \""
        val suffix = "\" with administrator privileges"
        assertTrue(last.startsWith(prefix) && last.endsWith(suffix), last)
        val literal = last.removePrefix(prefix).removeSuffix(suffix)
        val unescaped = literal.replace("\\\"", "\"").replace("\\\\", "\\")
        assertEquals(shell, unescaped)
    }

    @Test
    fun aQuoteAndABackslashInAnArgumentSurviveTheAppleScriptLayer() {
        val last = OsascriptElevation.commandFor(listOf("/tmp/a\"b\\c/uninstall.sh")).last()
        val prefix = "do shell script \""
        val suffix = "\" with administrator privileges"
        assertTrue(last.startsWith(prefix) && last.endsWith(suffix), last)
        val literal = last.removePrefix(prefix).removeSuffix(suffix)

        val out = StringBuilder()
        var i = 0
        while (i < literal.length) {
            if (literal[i] == '\\') {
                i++
                assertTrue(i < literal.length && literal[i] in "\\\"", "dangling or unknown escape in $literal")
            } else {
                assertTrue(literal[i] != '"', "unescaped quote in $literal")
            }
            out.append(literal[i])
            i++
        }

        assertEquals("'/tmp/a\"b\\c/uninstall.sh'", out.toString())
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

    private val windowsBinary = """C:\Program Files\KVN\app\resources\shoesd.exe"""

    /** What PowerShell will actually run: the `-EncodedCommand` argument, decoded. */
    private fun decodedScript(command: List<String>): String {
        assertEquals("-EncodedCommand", command[command.size - 2])
        return String(Base64.getDecoder().decode(command.last()), Charsets.UTF_16LE)
    }

    @Test
    fun windowsGetsUac() {
        assertIs<UacElevation>(Elevation.forOs("Windows 11"))
    }

    @Test
    fun uacRaisesTheConsentPromptThroughRunAs() {
        val command = UacElevation.command(windowsBinary)

        assertEquals("powershell.exe", command.first())
        val script = decodedScript(command)
        assertTrue("Verb         = 'RunAs'" in script, script)
        assertTrue("ArgumentList = 'install'" in script, script)
        assertTrue("""'C:\Program Files\KVN\app\resources\shoesd.exe'""" in script, script)
    }

    @Test
    fun theEncodedArgumentIsExactlyTheScript() {
        // A test that read `script()` alone would pass with a broken encoder.
        assertEquals(UacElevation.script(windowsBinary), decodedScript(UacElevation.command(windowsBinary)))
    }

    @Test
    fun aPathWithAQuoteCannotEscapeThePowerShellLiteral() {
        // `'` is legal in a Windows path; inside a single-quoted PowerShell
        // literal the only escape is doubling it.
        val script = UacElevation.script("""C:\Users\o'brien\shoesd.exe""")

        assertTrue("""'C:\Users\o''brien\shoesd.exe'""" in script, script)
    }

    @Test
    fun noArgumentNeedsWindowsCommandLineQuoting() {
        // ProcessBuilder re-quotes any argument with a space or a quote, and
        // PowerShell re-parses it by rules of its own. Base64 has neither.
        for (argument in UacElevation.command(windowsBinary)) {
            assertFalse(argument.any { it == ' ' || it == '"' }, argument)
        }
    }

    @Test
    fun aDismissedUacPromptIsACancel() {
        // ERROR_CANCELLED, which the script maps the Win32Exception onto.
        assertEquals("Installation was cancelled.", UacElevation.describe(RunOutcome.Exited(1223)))
    }

    @Test
    fun aUacLaunchFailureIsNotBlamedOnTheInstaller() {
        val message =
            assertNotNull(
                UacElevation.describe(
                    RunOutcome.Exited(1, "KVN-ELEVATION-FAILED: This command cannot be run due to the error: x"),
                ),
            )

        assertTrue("could not be shown" in message, message)
        assertFalse("exited with code" in message, message)
    }

    @Test
    fun aUacInstallerFailureNamesItsCode() {
        val message = assertNotNull(UacElevation.describe(RunOutcome.Exited(5)))

        assertTrue("5" in message, message)
    }

    @Test
    fun uacSuccessIsNotAFailure() {
        assertNull(UacElevation.describe(RunOutcome.Exited(0)))
    }

    @Test
    fun theUacManualCommandQuotesThePathForPowerShell() {
        val manual = UacElevation.manualCommand(windowsBinary)

        assertTrue("""& 'C:\Program Files\KVN\app\resources\shoesd.exe' install""" in manual, manual)
    }

    @Test
    fun theScriptAndTheDescriptionAgreeOnWhatItsExitsMean() {
        // The script is a resource and the meanings live in Kotlin; nothing
        // but this ties the two together.
        val script = UacElevation.script(windowsBinary)

        assertTrue("exit 1223" in script, script)
        assertTrue("'KVN-ELEVATION-FAILED: '" in script, script)
        assertFalse("__BINARY__" in script, script)
    }

    /** Uninstall goes through the same prompt as install, with only the verb changed. */
    @Test
    fun everyArmRunsTheUninstallVerbThroughTheSamePrompt() {
        assertEquals(listOf("pkexec", binary, "uninstall"), PkexecElevation.command(binary, DaemonAction.UNINSTALL))
        val osascript = OsascriptElevation.command(binary, DaemonAction.UNINSTALL)
        assertTrue("'$binary' uninstall" in osascript.last(), osascript.last())
        assertTrue("with administrator privileges" in osascript.last(), osascript.last())
        assertEquals("sudo $binary uninstall", OsascriptElevation.manualCommand(binary, DaemonAction.UNINSTALL))
    }

    /** Both placeholders replaced, and the verb a PowerShell literal like the path. */
    @Test
    fun theUacScriptCarriesTheVerbItWasAskedFor() {
        val install = UacElevation.script(windowsBinary)
        val uninstall = UacElevation.script(windowsBinary, DaemonAction.UNINSTALL)
        assertTrue("ArgumentList = 'install'" in install, install)
        assertTrue("ArgumentList = 'uninstall'" in uninstall, uninstall)
        assertFalse("__VERB__" in install || "__VERB__" in uninstall)
        assertEquals(uninstall, decodedScript(UacElevation.command(windowsBinary, DaemonAction.UNINSTALL)))
    }

    /** A cancelled removal is not described as a cancelled installation. */
    @Test
    fun failuresNameTheActionTheyInterrupted() {
        val cancelled = RunOutcome.Exited(1, "execution error: User canceled. (-128)")
        assertEquals("Removal was cancelled.", OsascriptElevation.describe(cancelled, DaemonAction.UNINSTALL))
        assertEquals("Installation was cancelled.", OsascriptElevation.describe(cancelled))
        val message = assertNotNull(UacElevation.describe(RunOutcome.Exited(5), DaemonAction.UNINSTALL))
        assertTrue("shoesd uninstall" in message, message)
    }
}
