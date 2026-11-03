package com.github.kvn.desktopApp.uninstall

import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `uninstall.sh` runs on a user's Mac once, as root, and deletes things. These
 * run it here against a fake root and a fake home.
 *
 *  - **`KVN_ROOT`** is a temp directory every system path is prefixed with.
 *  - **`HOME`** is another temp directory.
 *  - **`launchctl`, `security`, `defaults`, `pkill`, `sudo`** are stubs on
 *    `PATH` that append `name args` to a log, so nothing real is touched.
 *  - **`launchctl`** also keeps the job's state: `print` succeeds, the job
 *    loaded, until a `bootout` unloads it. `LAUNCHCTL_STUCK` makes the
 *    bootout leave it loaded.
 *  - **`dscl`** logs too, and answers `NFSHomeDirectory: $DSCL_HOME` when
 *    that is set; unset, it fails as for an unknown account.
 *  - **`shoesd`** is a stub that logs `shoesd uninstall` and removes the plist
 *    and itself, as the real one does.
 */
class UninstallScriptTest {
    private val dir: File = Files.createTempDirectory("kvn-uninstall").toFile()
    private val root = dir.resolve("root").apply { mkdirs() }
    private val home = dir.resolve("home").apply { mkdirs() }
    private val bin = dir.resolve("bin").apply { mkdirs() }
    private val log = dir.resolve("log")
    private val unloaded = dir.resolve("unloaded")
    private val script = File("packaging/macos/uninstall.sh").absoluteFile

    private val plist = root.resolve("Library/LaunchDaemons/com.shoesproxy.daemon.plist")
    private val binary = root.resolve("Library/PrivilegedHelperTools/shoesd")
    private val runDir = root.resolve("var/run/shoesd")
    private val logDir = root.resolve("var/log/shoesd")
    private val dbDir = root.resolve("var/db/shoesd")

    private val library = home.resolve("Library")
    private val perUser =
        listOf(
            library.resolve("Application Support/KVN"),
            library.resolve("Preferences/com.github.kvn.desktopApp.plist"),
            library.resolve("Saved Application State/com.github.kvn.desktopApp.savedState"),
            library.resolve("Caches/com.github.kvn.desktopApp"),
        )

    init {
        assumeTrue(File("/bin/sh").canExecute())
        for (name in listOf("security", "defaults", "pkill", "sudo")) {
            bin.resolve(name).apply {
                writeText(
                    "#!/bin/sh\necho \"$name \$*\" >> '${log.absolutePath}'\n" +
                        "exit \${${name.uppercase()}_EXIT:-0}\n",
                )
                setExecutable(true)
            }
        }
        bin.resolve("dscl").apply {
            writeText(
                "#!/bin/sh\necho \"dscl \$*\" >> '${log.absolutePath}'\n" +
                    "[ -n \"\${DSCL_HOME-}\" ] || exit 56\n" +
                    "echo \"NFSHomeDirectory: \$DSCL_HOME\"\n",
            )
            setExecutable(true)
        }
        bin.resolve("launchctl").apply {
            writeText(
                "#!/bin/sh\necho \"launchctl \$*\" >> '${log.absolutePath}'\n" +
                    "case \"\$1\" in\n" +
                    "  bootout) [ -n \"\${LAUNCHCTL_STUCK-}\" ] || : > '${unloaded.absolutePath}' ;;\n" +
                    "  print) [ -e '${unloaded.absolutePath}' ] && exit 113 ;;\n" +
                    "esac\nexit 0\n",
            )
            setExecutable(true)
        }
    }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun seedSystem(withBinary: Boolean = true) {
        plist.parentFile.mkdirs()
        plist.writeText("plist")
        if (withBinary) {
            binary.parentFile.mkdirs()
            binary.writeText(
                "#!/bin/sh\necho \"shoesd \$*\" >> '${log.absolutePath}'\n" +
                    "rm -f '${plist.absolutePath}' '${binary.absolutePath}'\n",
            )
            binary.setExecutable(true)
        }
        runDir.mkdirs()
        runDir.resolve("shoesd.sock").writeText("")
        logDir.mkdirs()
        logDir.resolve("shoesd.log").writeText("log")
        dbDir.mkdirs()
    }

    private fun seedUser() {
        for (path in perUser) {
            if (path.name.endsWith(".plist")) {
                path.parentFile.mkdirs()
                path.writeText("x")
            } else {
                path.mkdirs()
                path.resolve("k").writeText("x")
            }
        }
    }

    private class Result(
        val code: Int,
        val output: String,
    )

    private fun run(
        vararg args: String,
        env: Map<String, String> = emptyMap(),
        stdin: String = "",
        withRoot: Boolean = true,
    ): Result {
        val builder = ProcessBuilder(listOf("/bin/sh", script.path) + args)
        builder.redirectErrorStream(true)
        val e = builder.environment()
        e["PATH"] = "${bin.absolutePath}:/usr/bin:/bin"
        e["HOME"] = home.absolutePath
        e.remove("KVN_ROOT")
        e.remove("KVN_UID")
        e.remove("SUDO_USER")
        if (withRoot) e["KVN_ROOT"] = root.absolutePath
        e.putAll(env)
        val process = builder.start()
        process.outputStream.use { it.write(stdin.toByteArray()) }
        val output = process.inputStream.readBytes().decodeToString()
        return Result(process.waitFor(), output)
    }

    private fun logLines(): List<String> = if (log.exists()) log.readLines() else emptyList()

    @Test
    fun systemModeRunsTheInstalledShoesdUninstallThenRemovesItsDirectories() {
        seedSystem()
        val r = run("--system")
        assertEquals(0, r.code, r.output)
        assertTrue("shoesd uninstall" in logLines())
        for (f in listOf(plist, binary, runDir, logDir, dbDir)) assertFalse(f.exists(), f.path)
    }

    @Test
    fun systemModeWithoutAnInstalledBinaryBootsOutAndRemovesThePlistItself() {
        seedSystem(withBinary = false)
        val r = run("--system")
        assertEquals(0, r.code, r.output)
        assertTrue("launchctl bootout system/com.shoesproxy.daemon" in logLines())
        assertFalse(plist.exists())
    }

    @Test
    fun aRemainingRevertRecordIsKeptAndReported() {
        seedSystem()
        dbDir.resolve("applied.json").writeText("{}")
        val r = run("--system")
        // 3, not 0: the app must tell the user the routes may need a restart.
        assertEquals(3, r.code, r.output)
        assertTrue(dbDir.resolve("applied.json").exists())
        assertTrue("applied.json" in r.output)
        assertFalse(logDir.exists())
    }

    @Test
    fun runningWithNothingInstalledSucceedsAndChangesNothing() {
        assertEquals(0, run("--system").code)
        assertEquals(0, run("--system").code)
    }

    @Test
    fun userDataModeRemovesEveryPerUserPathAndTheKeychainItem() {
        seedUser()
        val r = run("--user-data", env = mapOf("SECURITY_EXIT" to "44"))
        assertEquals(0, r.code, r.output)
        for (f in perUser) assertFalse(f.exists(), f.path)
        val lines = logLines()
        assertTrue(
            "security delete-generic-password -s eu.anifantakis.ksafe.kvn -a kvn:__ksafe_master__" in lines,
            lines.toString(),
        )
        assertTrue(lines.none { "eu.anifantakis.ksafe.shared" in it }, lines.toString())
        assertTrue("defaults delete com.github.kvn.desktopApp" in lines, lines.toString())
    }

    @Test
    fun userDataModeRemovesKvnsStoreAndLeavesKSafesSharedDefaultAlone() {
        // Any JVM app on KSafe defaults shares this directory and its
        // Keychain item; KVN keeps its own store under Application Support.
        seedUser()
        val own =
            library.resolve("Application Support/KVN/kvn/eu_anifantakis_ksafe_datastore_kvn.preferences_pb").apply {
                parentFile.mkdirs()
                writeText("x")
            }
        val shared =
            home.resolve(".eu_anifantakis_ksafe/eu_anifantakis_ksafe_datastore.preferences_pb").apply {
                parentFile.mkdirs()
                writeText("x")
            }
        assertEquals(0, run("--user-data").code)
        assertFalse(own.exists())
        assertTrue(shared.exists())
    }

    @Test
    fun userDataModeLeavesOtherFilesAlone() {
        seedUser()
        val other = library.resolve("Application Support/Other").apply { mkdirs() }
        val pref = library.resolve("Preferences/com.example.plist").apply { writeText("x") }
        assertEquals(0, run("--user-data").code)
        assertTrue(other.exists())
        assertTrue(pref.exists())
    }

    @Test
    fun manualModeRefusesWithoutRoot() {
        seedSystem()
        seedUser()
        val r = run(env = mapOf("KVN_UID" to "501", "SUDO_USER" to "tester"), withRoot = false)
        assertEquals(1, r.code, r.output)
        assertTrue("sudo sh" in r.output, r.output)
        assertTrue(plist.exists() && binary.exists())
        for (f in perUser) assertTrue(f.exists(), f.path)
    }

    @Test
    fun manualModeRefusesWithoutSudoUserEvenAsRoot() {
        seedSystem()
        val r = run(env = mapOf("KVN_UID" to "0"), withRoot = false)
        assertEquals(1, r.code, r.output)
        assertTrue(plist.exists() && binary.exists())
        assertEquals(emptyList(), logLines())
    }

    @Test
    fun userDataModeRefusesAnEmptyHome() {
        seedUser()
        val r = run("--user-data", env = mapOf("HOME" to ""))
        assertEquals(1, r.code, r.output)
        assertEquals(emptyList(), logLines())
        for (f in perUser) assertTrue(f.exists(), f.path)
    }

    @Test
    fun manualModeWithNoAnswersKeepsDataAndApp() {
        seedSystem()
        seedUser()
        val app = root.resolve("Applications/KVN.app").apply { mkdirs() }
        val r = run(env = mapOf("SUDO_USER" to "tester"))
        assertEquals(0, r.code, r.output)
        assertFalse(plist.exists())
        assertFalse(binary.exists())
        for (f in perUser) assertTrue(f.exists(), f.path)
        assertTrue(logLines().none { it.startsWith("sudo ") }, logLines().toString())
        assertTrue(app.exists())
    }

    @Test
    fun manualModeWithYesAnswersRemovesDataAsTheUserAndTheApp() {
        seedSystem()
        val app = root.resolve("Applications/KVN.app").apply { mkdirs() }
        val r = run(env = mapOf("SUDO_USER" to "tester"), stdin = "y\ny\n")
        assertEquals(0, r.code, r.output)
        assertTrue(
            "sudo -H -u tester /bin/sh ${script.path} --user-data" in logLines(),
            logLines().toString(),
        )
        assertFalse(app.exists())
    }

    @Test
    fun manualModeClosesARunningKvnFirst() {
        seedSystem()
        val r = run(env = mapOf("SUDO_USER" to "tester"))
        assertEquals(0, r.code, r.output)
        val lines = logLines()
        // Only the invoking user's KVN: as root, a bare pkill closes every account's.
        val kill = lines.indexOf("pkill -x -U tester KVN")
        val uninstall = lines.indexOf("shoesd uninstall")
        assertTrue(kill >= 0 && uninstall > kill, lines.toString())
    }

    @Test
    fun systemModeLeavesEverythingWhileTheJobIsStillLoaded() {
        // shoesd 0.9.4's own uninstall ignores a failed bootout and deletes
        // the plist and binary anyway, so it must not run while still loaded.
        seedSystem()
        val r = run("--system", env = mapOf("LAUNCHCTL_STUCK" to "1"))
        assertEquals(2, r.code, r.output)
        assertTrue("still loaded" in r.output, r.output)
        assertTrue("launchctl print system/com.shoesproxy.daemon" in logLines(), logLines().toString())
        assertTrue(logLines().none { it.startsWith("shoesd ") }, logLines().toString())
        for (f in listOf(plist, binary, runDir, logDir, dbDir)) assertTrue(f.exists(), f.path)
    }

    @Test
    fun systemModeChecksTheJobIsGoneAfterTheBootout() {
        seedSystem()
        val r = run("--system")
        assertEquals(0, r.code, r.output)
        val lines = logLines()
        val bootout = lines.indexOf("launchctl bootout system/com.shoesproxy.daemon")
        val print = lines.indexOf("launchctl print system/com.shoesproxy.daemon")
        val uninstall = lines.indexOf("shoesd uninstall")
        assertTrue(bootout >= 0 && print > bootout, lines.toString())
        assertTrue(uninstall > print, "shoesd uninstall runs only after the job is confirmed gone: $lines")
    }

    @Test
    fun manualModeStopsWhenTheSystemPartFailed() {
        seedSystem()
        seedUser()
        val app = root.resolve("Applications/KVN.app").apply { mkdirs() }
        val r = run(env = mapOf("SUDO_USER" to "tester", "LAUNCHCTL_STUCK" to "1"), stdin = "y\ny\n")
        assertEquals(2, r.code, r.output)
        assertTrue("could not be fully removed" in r.output, r.output)
        assertTrue(logLines().none { it.startsWith("sudo ") }, logLines().toString())
        assertTrue(app.exists())
        assertTrue(plist.exists() && binary.exists())
        for (f in perUser) assertTrue(f.exists(), f.path)
    }

    @Test
    fun userDataModeFailsOnAKeychainErrorOtherThanNotFound() {
        seedUser()
        val r = run("--user-data", env = mapOf("SECURITY_EXIT" to "51"))
        assertEquals(2, r.code, r.output)
        assertTrue("Keychain" in r.output, r.output)
        for (f in perUser) assertFalse(f.exists(), f.path)
    }

    @Test
    fun userDataModeWithTheLockFlagKeepsOnlyTheInstanceLock() {
        seedUser()
        val kvn = library.resolve("Application Support/KVN")
        val lock = kvn.resolve("instance.lock").apply { writeText("") }
        val hidden = kvn.resolve(".hidden").apply { writeText("x") }
        val nested =
            kvn.resolve("kvn/store.preferences_pb").apply {
                parentFile.mkdirs()
                writeText("x")
            }
        val r = run("--user-data", "--keep-instance-lock")
        assertEquals(0, r.code, r.output)
        assertTrue(lock.exists())
        assertEquals(listOf("instance.lock"), kvn.list()?.toList(), kvn.list()?.toList().toString())
        assertFalse(hidden.exists())
        assertFalse(nested.exists())
        for (f in perUser.drop(1)) assertFalse(f.exists(), f.path)
    }

    @Test
    fun userDataModeWithoutTheLockFlagRemovesTheWholeKvnDirectory() {
        seedUser()
        val kvn = library.resolve("Application Support/KVN")
        kvn.resolve("instance.lock").writeText("")
        assertEquals(0, run("--user-data").code)
        assertFalse(kvn.exists())
    }

    @Test
    fun userDataModeRefusesAnUnknownSecondArgument() {
        seedUser()
        val r = run("--user-data", "--keep")
        assertEquals(1, r.code, r.output)
        for (f in perUser) assertTrue(f.exists(), f.path)
    }

    @Test
    fun manualModeStillFinishesWhenTheRevertRecordIsKeptAndExitsThree() {
        seedSystem()
        dbDir.resolve("applied.json").writeText("{}")
        val app = root.resolve("Applications/KVN.app").apply { mkdirs() }
        val r = run(env = mapOf("SUDO_USER" to "tester"), stdin = "y\ny\n")
        assertEquals(3, r.code, r.output)
        assertTrue("sudo -H -u tester /bin/sh ${script.path} --user-data" in logLines(), logLines().toString())
        assertFalse(app.exists())
        assertTrue("Restarting your Mac clears them." in r.output, r.output)
    }

    @Test
    fun manualModeFindsTheUsersAppsInTheHomeDirectoryServicesNames() {
        seedSystem()
        val userHome = "/Volumes/Data/home/tester"
        val app = root.resolve("${userHome.drop(1)}/Applications/KVN.app").apply { mkdirs() }
        val r = run(env = mapOf("SUDO_USER" to "tester", "DSCL_HOME" to userHome), stdin = "n\ny\n")
        assertEquals(0, r.code, r.output)
        assertTrue("dscl . -read /Users/tester NFSHomeDirectory" in logLines(), logLines().toString())
        assertTrue("Delete ${root.path}$userHome/Applications/KVN.app?" in r.output, r.output)
        assertFalse(app.exists())
    }

    @Test
    fun manualModeOffersNoHomeAppWhenTheHomeCannotBeFound() {
        seedSystem()
        root.resolve("Users/tester/Applications/KVN.app").mkdirs()
        val r = run(env = mapOf("SUDO_USER" to "tester"), stdin = "n\ny\n")
        assertEquals(0, r.code, r.output)
        assertTrue("Users/tester/Applications" !in r.output, r.output)
    }
}
