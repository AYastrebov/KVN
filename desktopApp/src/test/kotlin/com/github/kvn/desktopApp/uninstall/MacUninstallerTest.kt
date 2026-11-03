package com.github.kvn.desktopApp.uninstall

import com.github.kvn.desktopApp.daemon.RunOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `InjectDispatcher` is a production-code rule; here the unconfined dispatcher
 * keeps the recording runner on the test thread.
 */
@Suppress("InjectDispatcher")
class MacUninstallerTest {
    private val script: Path = Paths.get("/Applications/KVN.app/Contents/app/resources/uninstall.sh")
    private val commands = mutableListOf<List<String>>()
    private val unsetHooks = listOf("/usr/bin/env", "-u", "KVN_ROOT", "-u", "KVN_UID")

    private fun withoutHooks(mode: String) = unsetHooks + listOf("/bin/sh", script.toString(), mode)

    private fun uninstaller(
        scriptPath: Path? = script,
        helper: Boolean = true,
        outcome: RunOutcome = RunOutcome.Exited(0),
        outcomes: List<RunOutcome>? = null,
        trash: (File) -> Boolean = { true },
    ) = MacUninstaller(
        script = { scriptPath },
        helperInstalled = { helper },
        runner = {
            commands += it
            outcomes?.getOrNull(commands.size - 1) ?: outcome
        },
        trash = trash,
        dispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun withTheHelperInstalledItRunsTheSystemPartElevatedThenTheUserData() {
        val result = runBlocking { uninstaller().uninstall(UninstallChoice(keepUserData = false)) }

        assertTrue(result.isSuccess)
        assertEquals(2, commands.size)
        assertEquals("osascript", commands[0].first())
        assertTrue("--system" in commands[0].last(), commands[0].last())
        assertEquals(withoutHooks("--user-data"), commands[1])
    }

    @Test
    fun bothCommandsUnsetTheTestHooks() {
        runBlocking { uninstaller().uninstall(UninstallChoice(keepUserData = false)) }

        val elevated = commands[0].last()
        assertTrue("'-u' 'KVN_ROOT' '-u' 'KVN_UID'" in elevated, elevated)
        assertEquals(unsetHooks, commands[1].take(unsetHooks.size))
    }

    @Test
    fun userDataFailingAfterTheSystemPartIsATypedFailure() {
        val result =
            runBlocking {
                uninstaller(outcomes = listOf(RunOutcome.Exited(0), RunOutcome.Exited(1, "rm: busy")))
                    .uninstall(UninstallChoice(keepUserData = false))
            }

        assertTrue(result.exceptionOrNull() is UserDataRemovalException)
        assertEquals("rm: busy", result.exceptionOrNull()?.message)
        assertEquals(2, commands.size)
    }

    @Test
    fun aSystemFailureThatIsNotACancelSkipsUserData() {
        val result =
            runBlocking {
                uninstaller(outcome = RunOutcome.Exited(2, "boom"))
                    .uninstall(UninstallChoice(keepUserData = false))
            }

        assertTrue(result.isFailure)
        assertFalse(result.exceptionOrNull() is UserDataRemovalException)
        assertEquals(1, commands.size)
    }

    @Test
    fun keepingUserDataRunsOnlyTheSystemPart() {
        val result = runBlocking { uninstaller().uninstall(UninstallChoice(keepUserData = true)) }

        assertTrue(result.isSuccess)
        assertEquals(1, commands.size)
        assertEquals("osascript", commands[0].first())
    }

    @Test
    fun withNoHelperInstalledThereIsNoAdministratorPrompt() {
        val result = runBlocking { uninstaller(helper = false).uninstall(UninstallChoice(keepUserData = false)) }

        assertTrue(result.isSuccess)
        assertTrue(commands.none { it.first() == "osascript" }, commands.toString())
        assertEquals(listOf(withoutHooks("--user-data")), commands)
    }

    @Test
    fun aCancelledPromptRemovesNothingAndSkipsUserData() {
        val result =
            runBlocking {
                uninstaller(outcome = RunOutcome.Exited(1, "User canceled. (-128)"))
                    .uninstall(UninstallChoice(keepUserData = false))
            }

        assertTrue(result.isFailure)
        assertEquals("Removal was cancelled.", result.exceptionOrNull()?.message)
        assertEquals(1, commands.size)
    }

    @Test
    fun aMissingScriptIsAFailureAndRunsNothing() {
        val result = runBlocking { uninstaller(scriptPath = null).uninstall(UninstallChoice(keepUserData = false)) }

        assertTrue(result.isFailure)
        assertTrue(commands.isEmpty())
    }

    @Test
    fun appBundleIsThreeLevelsUpOnlyForAnAppBundle() {
        assertEquals(
            Paths.get("/Applications/KVN.app"),
            appBundle(Paths.get("/Applications/KVN.app/Contents/app/resources")),
        )
        assertNull(appBundle(Paths.get("/opt/kvn/lib/app/resources")))
        assertNull(appBundle(null))
    }

    @Test
    fun macHelperInstalledSeesThePlistOrTheBinary() {
        val none = Files.createTempDirectory("kvn-root")
        assertFalse(macHelperInstalled(none))

        val plist = Files.createTempDirectory("kvn-root")
        Files.createDirectories(plist.resolve("Library/LaunchDaemons"))
        Files.createFile(plist.resolve("Library/LaunchDaemons/com.shoesproxy.daemon.plist"))
        assertTrue(macHelperInstalled(plist))

        val binary = Files.createTempDirectory("kvn-root")
        Files.createDirectories(binary.resolve("Library/PrivilegedHelperTools"))
        Files.createFile(binary.resolve("Library/PrivilegedHelperTools/shoesd"))
        assertTrue(macHelperInstalled(binary))
    }

    @Test
    fun trashBundleReportsAFailedMove() {
        var asked = false
        val result =
            uninstaller(helper = false, trash = {
                asked = true
                false
            }).trashBundle()

        assertTrue(asked)
        assertFalse(result)
    }

    @Test
    fun trashBundleMovesTheAppBundle() {
        val received = mutableListOf<File>()
        val result =
            uninstaller(helper = false, trash = {
                received += it
                true
            }).trashBundle()

        assertTrue(result)
        assertEquals(listOf(File("/Applications/KVN.app")), received)
    }

    @Test
    fun trashBundleDoesNothingWhileTheHelperIsStillInstalled() {
        var asked = false
        val result =
            uninstaller(helper = true, trash = {
                asked = true
                true
            }).trashBundle()

        assertFalse(result)
        assertFalse(asked)
    }
}
