package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The MSI's actions are rows nothing checks until a tester installs or
 * removes KVN: a wrong type bit runs the daemon as the user (and it refuses,
 * unelevated) or fails the whole install on its exit code, a wrong condition
 * uninstalls the service in the middle of an upgrade, and closing KVN after
 * the files-in-use check is closing it too late.
 */
class MsiDaemonActionsTest {
    private val install = msiDaemonActions.single { it.target == "install" }
    private val uninstall = msiDaemonActions.single { it.target == "uninstall" }
    private val closeCommand = msiDaemonActions.single { it.source == "WixQuietExecCmdLine" }
    private val close = msiDaemonActions.single { it.target == "WixQuietExec" }

    @Test
    fun theDaemonRunsFromItsInstalledFileDeferredAsTheSystemIgnoringItsExitCode() {
        // 18 exe-from-file + 64 ignore exit + 1024 deferred + 2048 no impersonation.
        assertEquals(3154, install.type)
        assertEquals(3154, uninstall.type)
        assertEquals(DAEMON_FILE, install.source)
        assertEquals(DAEMON_FILE, uninstall.source)
    }

    @Test
    fun installRunsAfterTheFilesAreInstalledOnAnythingButARemoval() {
        assertEquals("NOT REMOVE~=\"ALL\"", install.condition)
        // After InstallFiles (4000) and CreateShortcuts (4500), before WriteRegistryValues (5000).
        assertTrue(install.sequence in 4501..4999, "${install.sequence}")
    }

    @Test
    fun uninstallRunsOnlyOnARealRemovalBeforeItsBinaryIsDeleted() {
        assertTrue("REMOVE~=\"ALL\"" in uninstall.condition)
        assertTrue("NOT UPGRADINGPRODUCTCODE" in uninstall.condition, "an upgrade must keep the service")
        // Deferred actions live between InstallInitialize (1500) and
        // RemoveFiles (3500), which deletes shoesd.exe.
        assertTrue(uninstall.sequence in 1501..3499, "${uninstall.sequence}")
    }

    @Test
    fun kvnIsClosedBeforeTheOldVersionsFilesAreChecked() {
        // The command is set first, then WiX's quiet exec runs it, ignoring its exit code.
        assertEquals(51, closeCommand.type)
        assertEquals(65, close.type)
        assertEquals("WixCA", close.source)
        assertTrue(closeCommand.sequence < close.sequence)
        // After FindRelatedProducts (25), before RemoveExistingProducts (798):
        // an upgrade checks the old version's files in use there.
        assertTrue(close.sequence in 26..797, "${close.sequence}")
        val stop = "Get-Process -Name KVN -ErrorAction SilentlyContinue | Stop-Process -Force; exit 0"
        assertTrue(stop in closeCommand.target, closeCommand.target)
        assertTrue("\\v1.0\\powershell.exe" in closeCommand.target)
        assertTrue("JP_UPGRADABLE_FOUND" in close.condition && "Installed" in close.condition)
    }

    @Test
    fun aPathWithAQuoteStaysOneLiteral() {
        assertEquals("'C:\\it''s\\KVN.msi'", psLiteral("C:\\it's\\KVN.msi"))
    }

    @Test
    fun theScriptNamesEveryActionAndEndsWithItsVerdict() {
        val script = msiDaemonActionsScript("C:\\out\\KVN-0.4.404.msi", "shoesd.exe")
        msiDaemonActions.forEach { action ->
            // The condition's double quotes inside a single-quoted literal need no escaping.
            val sequence =
                "INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) " +
                    "VALUES ('${action.name}', '${action.condition}', ${action.sequence})"
            assertTrue(psLiteral(sequence) in script, action.name)
            val source = if (action.source == DAEMON_FILE) "''' + \$key + '''" else "''${action.source}''"
            assertTrue(
                "VALUES (''${action.name}'', ${action.type}, $source, ''${action.target}'')" in script,
                action.name,
            )
        }
        assertTrue(script.trimEnd().endsWith("'$MSI_ACTIONS_ADDED'"))
        assertTrue("'C:\\out\\KVN-0.4.404.msi'" in script)
    }

    @Test
    fun onlyAWindowsHostWrapsItsMsis() {
        assertEquals(
            listOf("packageMsi", "packageReleaseMsi"),
            msiPackagingTargets("Windows 11").map { it.packagingTaskName },
        )
        assertEquals("addDaemonServiceToPackageReleaseMsi", msiPackagingTargets("Windows 11")[1].msiTaskName)
        assertTrue(msiPackagingTargets("Linux").isEmpty())
        assertTrue(msiPackagingTargets("Mac OS X").isEmpty())
    }
}
