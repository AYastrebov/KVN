package com.github.kvn.desktopApp.uninstall

import com.github.kvn.desktopApp.daemon.RunOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
        pending: Boolean = helper,
        outcome: RunOutcome = RunOutcome.Exited(0),
        outcomes: List<RunOutcome>? = null,
        throwOnCall: Int? = null,
        trash: (File) -> Boolean = { true },
    ) = MacUninstaller(
        script = { scriptPath },
        helperInstalled = { helper },
        systemCleanupPending = { pending },
        runner = {
            commands += it
            if (commands.size == throwOnCall) throw IOException("Cannot run program")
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

    private val keychainFailure =
        "Could not delete KVN's Keychain item (status 51).\nSome steps failed; see the messages above."

    @Test
    fun aUserDataFailureKeepsTheFailedStepAndNotOnlyTheSummaryLine() {
        val result =
            runBlocking {
                uninstaller(outcomes = listOf(RunOutcome.Exited(0), RunOutcome.Exited(2, keychainFailure)))
                    .uninstall(UninstallChoice(keepUserData = false))
            }

        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue("Could not delete KVN's Keychain item (status 51)." in message, message)
        assertTrue("Some steps failed" in message, message)
    }

    @Test
    fun aSystemFailureKeepsTheFailedStepAndNotOnlyTheSummaryLine() {
        val output = "  The KVN helper is still loaded.  \n\n$keychainFailure\n"
        val result =
            runBlocking {
                uninstaller(outcome = RunOutcome.Exited(2, output)).uninstall(UninstallChoice(keepUserData = true))
            }

        val message = result.exceptionOrNull()?.message.orEmpty()
        assertEquals(
            "The KVN helper is still loaded.\nCould not delete KVN's Keychain item (status 51).\n" +
                "Some steps failed; see the messages above.",
            message,
        )
    }

    @Test
    fun aLongFailureKeepsOnlyTheLastEightLines() {
        val output = (1..12).joinToString("\n") { "line $it" }
        val result =
            runBlocking {
                uninstaller(outcomes = listOf(RunOutcome.Exited(0), RunOutcome.Exited(2, output)))
                    .uninstall(UninstallChoice(keepUserData = false))
            }

        assertEquals((5..12).joinToString("\n") { "line $it" }, result.exceptionOrNull()?.message)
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

    /** An earlier attempt removed the helper's files and then failed on a directory. */
    @Test
    fun aPendingSystemCleanupRunsTheSystemPartWithNoHelperLeft() {
        val result =
            runBlocking {
                uninstaller(helper = false, pending = true).uninstall(UninstallChoice(keepUserData = true))
            }

        assertTrue(result.isSuccess)
        assertEquals(1, commands.size)
        assertEquals("osascript", commands[0].first())
    }

    @Test
    fun aSystemStepThatCannotStartIsAFailureNotAThrow() {
        val result =
            runBlocking { uninstaller(throwOnCall = 1).uninstall(UninstallChoice(keepUserData = false)) }

        assertTrue(result.isFailure)
        assertFalse(result.exceptionOrNull() is UserDataRemovalException)
        assertEquals(1, commands.size)
    }

    @Test
    fun aUserDataStepThatCannotStartIsAUserDataFailure() {
        val result =
            runBlocking { uninstaller(throwOnCall = 2).uninstall(UninstallChoice(keepUserData = false)) }

        assertTrue(result.exceptionOrNull() is UserDataRemovalException, result.toString())
        assertEquals(2, commands.size)
    }

    @Test
    fun aCancellationFromAStepIsRethrown() {
        val cancelling =
            MacUninstaller(
                script = { script },
                helperInstalled = { true },
                systemCleanupPending = { true },
                runner = { throw CancellationException("cancelled") },
                trash = { true },
                dispatcher = Dispatchers.Unconfined,
            )

        assertFailsWith<CancellationException> {
            runBlocking { cancelling.uninstall(UninstallChoice(keepUserData = false)) }
        }
    }

    @Test
    fun systemCleanupIsNotPendingOnACleanRoot() {
        assertFalse(macSystemCleanupPending(Files.createTempDirectory("kvn-root")))
    }

    @Test
    fun systemCleanupIsPendingWhileThePlistOrTheBinaryIsLeft() {
        for (file in listOf(
            "Library/LaunchDaemons/com.shoesproxy.daemon.plist",
            "Library/PrivilegedHelperTools/shoesd",
        )) {
            val root = Files.createTempDirectory("kvn-root")
            Files.createDirectories(root.resolve(file).parent)
            Files.createFile(root.resolve(file))
            assertTrue(macSystemCleanupPending(root), file)
        }
    }

    @Test
    fun systemCleanupIsPendingWhileTheSocketOrLogDirectoryIsLeft() {
        for (dir in listOf("var/run/shoesd", "var/log/shoesd")) {
            val root = Files.createTempDirectory("kvn-root")
            Files.createDirectories(root.resolve(dir))
            assertTrue(macSystemCleanupPending(root), dir)
        }
    }

    @Test
    fun anEmptyDatabaseDirectoryIsNotPending() {
        val root = Files.createTempDirectory("kvn-root")
        Files.createDirectories(root.resolve("var/db/shoesd"))
        assertFalse(macSystemCleanupPending(root))
    }

    @Test
    fun systemCleanupIsPendingForAnythingInTheDatabaseBesidesTheRecord() {
        val root = Files.createTempDirectory("kvn-root")
        val db = Files.createDirectories(root.resolve("var/db/shoesd"))
        Files.createFile(db.resolve("applied.json"))
        Files.createFile(db.resolve("other"))
        assertTrue(macSystemCleanupPending(root))
    }

    @Test
    fun onlyTheKeptRevertRecordIsNotPending() {
        val root = Files.createTempDirectory("kvn-root")
        val db = Files.createDirectories(root.resolve("var/db/shoesd"))
        Files.createFile(db.resolve("applied.json"))
        assertFalse(macSystemCleanupPending(root))
    }

    @Test
    fun anUnreadableDatabaseDirectoryIsPending() {
        val root = Files.createTempDirectory("kvn-root")
        // A file where the directory should be: listing it fails, as an unreadable one does.
        Files.createDirectories(root.resolve("var/db"))
        Files.createFile(root.resolve("var/db/shoesd"))
        assertTrue(macSystemCleanupPending(root))
    }
}
