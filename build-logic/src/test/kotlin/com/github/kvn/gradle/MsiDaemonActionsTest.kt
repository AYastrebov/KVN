package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The MSI's actions are rows nothing checks until a tester installs or
 * removes KVN: a wrong type bit runs the daemon as the user (and it refuses,
 * unelevated) or fails the whole install on its exit code, a wrong condition
 * uninstalls the service in the middle of an upgrade, closing KVN after the
 * files-in-use check is closing it too late, and a rollback that runs at the
 * wrong moment deletes a service it never created.
 */
class MsiDaemonActionsTest {
    private val install = msiDaemonActions.single { it.name == "KvnInstallDaemon" }
    private val uninstall = msiDaemonActions.single { it.name == "KvnUninstallDaemon" }
    private val installRollback = msiDaemonActions.single { it.name == "KvnInstallDaemonRollback" }
    private val uninstallRollback = msiDaemonActions.single { it.name == "KvnUninstallDaemonRollback" }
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
    fun eachDaemonActionHasARollbackThatUndoesIt() {
        // 3154 + 256 rollback-only.
        assertEquals(3410, installRollback.type)
        assertEquals(3410, uninstallRollback.type)
        assertEquals("uninstall", installRollback.target)
        assertEquals("install", uninstallRollback.target)
        // Scheduled just before the action it undoes: a rollback runs the
        // script backwards, so it is reached once everything after is undone.
        assertEquals(install.sequence - 1, installRollback.sequence)
        assertEquals(uninstall.sequence - 1, uninstallRollback.sequence)
        assertEquals(uninstall.condition, uninstallRollback.condition)
    }

    @Test
    fun rollingBackAnInstallRemovesOnlyAServiceItCreated() {
        assertTrue(installRollback.condition.startsWith(install.condition), installRollback.condition)
        assertTrue("AND NOT $SHOESD_SERVICE_PROPERTY" in installRollback.condition, installRollback.condition)
        val search = msiSearchStatements.joinToString("\n")
        assertTrue("'$SHOESD_SERVICE_PROPERTY', 'KvnShoesdService'" in search, search)
        assertTrue("'SYSTEM\\CurrentControlSet\\Services\\shoesd', 'ImagePath', 18" in search, search)
    }

    @Test
    fun kvnIsClosedBeforeTheOldVersionsFilesAreCheckedOrTheInstallStops() {
        // The command is set first, then WiX's quiet exec runs it -- its
        // result checked (1, not 65), so a KVN left running ends the install.
        assertEquals(51, closeCommand.type)
        assertEquals(1, close.type)
        assertEquals("WixCA", close.source)
        assertTrue(closeCommand.sequence < close.sequence)
        // After FindRelatedProducts (25), before RemoveExistingProducts (798):
        // an upgrade checks the old version's files in use there.
        assertTrue(close.sequence in 26..797, "${close.sequence}")
        assertTrue("Stop-Process -Force -PassThru" in closeCommand.target, closeCommand.target)
        assertTrue("Wait-Process -Timeout 10" in closeCommand.target, closeCommand.target)
        val verdict = "if (Get-Process -Name KVN -ErrorAction SilentlyContinue) { exit 1 }; exit 0"
        assertTrue(verdict in closeCommand.target, closeCommand.target)
        assertTrue("\\v1.0\\powershell.exe" in closeCommand.target)
        assertTrue("JP_UPGRADABLE_FOUND" in close.condition && "Installed" in close.condition)
    }

    @Test
    fun aPathWithAQuoteStaysOneLiteral() {
        assertEquals("'C:\\it''s\\KVN.msi'", psLiteral("C:\\it's\\KVN.msi"))
    }

    @Test
    fun theScriptNamesEveryRowAndEndsWithItsVerdict() {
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
        msiSearchStatements.forEach { assertTrue("Exec ${psLiteral(it)}" in script, it) }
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
