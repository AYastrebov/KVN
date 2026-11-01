package com.github.kvn.gradle

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The maintainer scripts run once per install, upgrade and removal on a
 * tester's machine and nowhere else, so these run them here. A wrong argument
 * guard uninstalls the daemon in the middle of an upgrade; a failed command
 * under jpackage's `set -e` fails the package; a missing close leaves the
 * daemon's stop waiting on a running KVN.
 *
 * The machine is faked where it has to be and real where it can be:
 *
 *  - **systemd** is a directory the scripts are pointed at — [systemd], which
 *    exists, or [noSystemd], which does not — so both answers run on any host.
 *  - **KVN** is a real process ([fakeKvn]): a `sleep` this test starts, listed
 *    under the name `KVN` in a fake `/proc` ([procDir]) that holds nothing
 *    else. The scripts signal real pids, but only this test's.
 *  - **the daemon** is a stub that logs its arguments and, given `WATCH_PID`,
 *    whether that KVN was already gone when it ran.
 *
 * Skipped on a host with no `/bin/sh` or `/proc` (Windows, macOS).
 */
class LinuxDaemonScriptletsTest {
    private val dir: File = Files.createTempDirectory("kvn-scriptlets").toFile()
    private val log = dir.resolve("log")
    private val daemon = dir.resolve("shoes d's") // a space and a quote, to exercise shQuote
    private val procDir = dir.resolve("proc").apply { mkdirs() }

    private val systemd = ScriptletHost(dir.resolve("run-systemd-system").apply { mkdirs() }.path, procDir.path)
    private val noSystemd = ScriptletHost(dir.resolve("no-such-dir").path, procDir.path)

    private val canRun = File("/bin/sh").canExecute() && File("/proc/self").isDirectory
    private val spawned = mutableListOf<Process>()

    init {
        val bin = dir.resolve("bin").apply { mkdirs() }
        // A short real wait, so a process this test killed is reaped before
        // the script looks again; the exit code comes from SLEEP_EXIT.
        bin.resolve("sleep").apply {
            writeText(
                "#!/bin/sh\necho \"sleep \$*\" >> '${log.absolutePath}'\n" +
                    "command -p sleep 0.2\nexit \${SLEEP_EXIT:-0}\n",
            )
            setExecutable(true)
        }
        daemon.writeText(
            """
            #!/bin/sh
            kvn=
            if [ -n "${'$'}WATCH_PID" ]; then
              kvn=" kvn=alive"
              for _ in 1 2 3 4 5 6 7 8 9 10; do
                if [ ! -d "/proc/${'$'}WATCH_PID" ] || grep -q '^[^)]*) Z' "/proc/${'$'}WATCH_PID/stat" 2>/dev/null; then
                  kvn=" kvn=gone"; break
                fi
                command -p sleep 0.2
              done
            fi
            echo "shoesd ${'$'}*${'$'}kvn" >> '${log.absolutePath}'
            exit ${'$'}{DAEMON_EXIT:-0}
            """.trimIndent() + "\n",
        )
        daemon.setExecutable(true)
    }

    @AfterTest
    fun cleanUp() {
        spawned.forEach { it.destroyForcibly() }
        dir.deleteRecursively()
    }

    /**
     * Starts a process and lists it in [procDir] as [name]. A direct child of
     * this JVM (`exec sleep`), so Java's process reaper collects it the moment
     * it dies. An orphan would rely on the host's init to reap it, and in a
     * container whose init does not, a closed KVN stays a zombie that `kill -0`
     * still finds. [ignoreTerm] makes it outlive SIGTERM: an ignored signal
     * stays ignored across `exec`.
     */
    private fun fakeKvn(
        name: String = "KVN",
        ignoreTerm: Boolean = false,
    ): Long {
        val trap = if (ignoreTerm) "trap '' TERM; " else ""
        val process =
            ProcessBuilder("/bin/sh", "-c", "${trap}exec sleep 300")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        val pid = process.pid()
        spawned += process
        procDir
            .resolve("$pid")
            .apply { mkdirs() }
            .resolve("comm")
            .writeText("$name\n")
        return pid
    }

    /** Running, not a zombie waiting to be reaped. */
    private fun running(pid: Long): Boolean {
        val stat = File("/proc/$pid/stat")
        return stat.isFile &&
            runCatching {
                stat
                    .readText()
                    .substringAfterLast(')')
                    .trim()
                    .first() != 'Z'
            }.getOrDefault(false)
    }

    /**
     * Runs [script] with [args] and returns its exit code and the stubs' log.
     * The waits are left out unless [withWaits]: how many a close takes
     * depends on how fast a signalled process exits, and only the closing
     * tests are about that.
     */
    private fun run(
        script: String,
        vararg args: String,
        env: Map<String, String> = emptyMap(),
        withWaits: Boolean = false,
    ): Pair<Int, List<String>> {
        log.delete()
        val file = dir.resolve("script.sh").apply { writeText(script) }
        val process =
            ProcessBuilder(listOf("/bin/sh", file.absolutePath) + args)
                .redirectErrorStream(true)
                .apply {
                    environment()["PATH"] = dir.resolve("bin").absolutePath + ":" + System.getenv("PATH")
                    environment().putAll(env)
                }.start()
        process.inputStream.readAllBytes()
        val code = process.waitFor()
        val calls = if (log.isFile) log.readLines() else emptyList()
        return code to (if (withWaits) calls else calls.filterNot { it.startsWith("sleep ") })
    }

    private fun daemonCall(vararg argv: String): List<String> = listOf("shoesd " + argv.joinToString(" "))

    // --- deb ------------------------------------------------------------

    private val deb = LinuxDaemonScriptlets.deb(daemon.absolutePath, systemd)

    /** jpackage's deb maintainer scripts, trimmed to their working lines. */
    private fun jpackageDebScript(cases: String): String =
        "#!/bin/sh\n# comment\n\nset -e\n\npackage_type=deb\n\n\ncase \"$1\" in\n$cases\n" +
            "    *)\n        echo \"unknown argument \\`$1'\" >&2\n        exit 1\n    ;;\nesac\n\nexit 0\n"

    /** jpackage's preinst, prerm and postinst with [additions] in them. */
    private fun debScripts(additions: DebScriptlets): List<String> =
        listOf(
            "    install|upgrade)\n    ;;\n    abort-upgrade)\n    ;;" to additions.preinst,
            "    remove|upgrade|deconfigure)\n    ;;\n    failed-upgrade)\n    ;;" to additions.prerm,
            "    configure)\n    ;;\n    abort-upgrade|abort-remove|abort-deconfigure)\n    ;;" to additions.postinst,
        ).map { (cases, addition) -> LinuxDaemonScriptlets.intoDebScript(jpackageDebScript(cases), addition) }

    private val debScripts = debScripts(deb)
    private val preinst = debScripts[0]
    private val prerm = debScripts[1]
    private val postinst = debScripts[2]

    @Test
    fun theDebLinesGoAfterSetEAndAheadOfJpackagesCase() {
        val lines = postinst.lines()
        val marker = lines.indexOf(LinuxDaemonScriptlets.MARKER)
        assertTrue(marker > lines.indexOf("set -e"), postinst)
        assertTrue(marker < lines.indexOfFirst { it.startsWith("case ") }, postinst)
        assertEquals(
            postinst,
            LinuxDaemonScriptlets.intoDebScript(postinst, deb.postinst),
            "a second pass adds nothing",
        )
        assertFailsWith<IllegalStateException> { LinuxDaemonScriptlets.intoDebScript("#!/bin/sh\nexit 0\n", deb.prerm) }
    }

    @Test
    fun aDebUpgradeClosesKvnAndReinstallsTheDaemonAndNeverUninstallsIt() {
        if (!canRun) return
        val kvn = fakeKvn()
        assertEquals(0 to emptyList(), run(preinst, "upgrade", "0.4.0-400"))
        assertFalse(running(kvn), "closed before the files are replaced")
        assertEquals(0 to emptyList(), run(prerm, "upgrade", "0.4.0-401"))
        assertEquals(0 to daemonCall("install", "--group", "sudo"), run(postinst, "configure", "0.4.0-400"))
    }

    @Test
    fun aFirstDebInstallInstallsTheDaemon() {
        if (!canRun) return
        val bystander = fakeKvn(name = "KVNd")
        assertEquals(0 to emptyList(), run(preinst, "install"))
        assertEquals(0 to daemonCall("install", "--group", "sudo"), run(postinst, "configure", ""))
        assertTrue(running(bystander), "only a process named exactly KVN is closed")
    }

    @Test
    fun theDebInstallClosesAKvnStartedSinceUnpack() {
        if (!canRun) return
        // dpkg --unpack, KVN started, dpkg --configure later.
        val kvn = fakeKvn()
        assertEquals(
            0 to daemonCall("install", "--group", "sudo", "kvn=gone"),
            run(postinst, "configure", "0.4.0-400", env = mapOf("WATCH_PID" to "$kvn")),
        )
    }

    @Test
    fun aDebRemovalClosesKvnThenUninstallsTheDaemonAndAFailedOnePutsItBack() {
        if (!canRun) return
        val kvn = fakeKvn()
        assertEquals(0 to daemonCall("uninstall", "kvn=gone"), run(prerm, "remove", env = mapOf("WATCH_PID" to "$kvn")))
        assertEquals(0 to daemonCall("install", "--group", "sudo"), run(postinst, "abort-remove"))
    }

    @Test
    fun aDaemonThatFailsNeverFailsTheDebUnderSetE() {
        if (!canRun) return
        val failing = mapOf("DAEMON_EXIT" to "1")
        // The daemon was called and failed, not skipped.
        assertEquals(0 to daemonCall("install", "--group", "sudo"), run(postinst, "configure", "", env = failing))
        assertEquals(0 to daemonCall("uninstall"), run(prerm, "remove", env = failing))
    }

    // --- rpm ------------------------------------------------------------

    private val rpm = LinuxDaemonScriptlets.rpm(daemon.absolutePath, systemd)

    @Test
    fun anRpmUpgradeClosesKvnAndReinstallsTheDaemonAndNeverUninstallsIt() {
        if (!canRun) return
        val kvn = fakeKvn()
        assertEquals(0 to emptyList(), run(rpm.pre, "2"))
        assertFalse(running(kvn), "closed before the files are replaced")
        // The old package's %preun on an upgrade.
        val started = fakeKvn()
        assertEquals(0 to emptyList(), run(rpm.preun, "1"))
        assertTrue(running(started), "an upgrade's %preun closes nothing")
        assertEquals(
            0 to daemonCall("install", "--group", "wheel", "kvn=gone"),
            run(rpm.posttrans, env = mapOf("WATCH_PID" to "$started")),
        )
    }

    @Test
    fun aFirstRpmInstallClosesNothing() {
        if (!canRun) return
        val kvn = fakeKvn()
        assertEquals(0 to emptyList(), run(rpm.pre, "1"))
        assertTrue(running(kvn))
    }

    @Test
    fun anRpmRemovalClosesKvnThenUninstallsTheDaemon() {
        if (!canRun) return
        val kvn = fakeKvn()
        assertEquals(0 to daemonCall("uninstall", "kvn=gone"), run(rpm.preun, "0", env = mapOf("WATCH_PID" to "$kvn")))
        val failing = mapOf("DAEMON_EXIT" to "1")
        assertEquals(0 to daemonCall("uninstall"), run(rpm.preun, "0", env = failing))
        assertEquals(0 to daemonCall("install", "--group", "wheel"), run(rpm.posttrans, env = failing))
    }

    /** jpackage's scriptlets as rpmrebuild writes them into the spec, verbatim from 0.4.0-385. */
    private val jpackageSpecTail =
        """
        %attr(0644, root, root) "/opt/kvn/lib/runtime/release"

        %pre -p /bin/sh
        package_type=rpm

        if [ "${'$'}1" = 2 ]; then
          true;
        fi


        %post -p /bin/sh
        package_type=rpm

        xdg-desktop-menu install /opt/kvn/lib/kvn-KVN.desktop


        %preun -p /bin/sh
        package_type=rpm


        xdg-desktop-menu uninstall /opt/kvn/lib/kvn-KVN.desktop


        %changelog
        """.trimIndent() + "\n"

    @Test
    fun theSpecFilterAddsEachScriptletInItsSectionAndGuardsTheMenuRemoval() {
        if (!canRun) return
        val pre = dir.resolve("pre.sh").apply { writeText(rpm.pre + "\n") }
        val preun = dir.resolve("preun.sh").apply { writeText(rpm.preun + "\n") }
        val posttrans = dir.resolve("posttrans.sh").apply { writeText(rpm.posttransSection) }
        val filter =
            dir.resolve("filter.sh").apply {
                writeText(
                    LinuxDaemonScriptlets.rpmSpecFilter(pre.absolutePath, preun.absolutePath, posttrans.absolutePath),
                )
            }
        val process = ProcessBuilder("/bin/sh", filter.absolutePath).start()
        process.outputStream.use { it.write(jpackageSpecTail.toByteArray()) }
        val spec = process.inputStream.readAllBytes().decodeToString()
        assertEquals(0, process.waitFor(), spec)

        fun section(header: String): String = spec.substringAfter("$header\n").substringBefore("\n%")

        assertTrue(section("%pre -p /bin/sh").startsWith(rpm.pre), spec)
        assertTrue(section("%preun -p /bin/sh").startsWith(rpm.preun), spec)
        assertTrue("if [ \"\$1\" = 0 ]; then xdg-desktop-menu uninstall" in section("%preun -p /bin/sh"), spec)
        assertTrue(LinuxDaemonScriptlets.MARKER !in section("%post -p /bin/sh"), spec)
        assertEquals(rpm.posttrans, spec.substringAfter("%posttrans -p /bin/sh\n").trimEnd(), spec)
        assertTrue(spec.indexOf("%posttrans") > spec.indexOf("%changelog"), "appended, after every other section")
    }

    // --- closing KVN ----------------------------------------------------

    @Test
    fun closingEndsEveryKvnAndNothingElse() {
        if (!canRun) return
        val kvns = listOf(fakeKvn(), fakeKvn())
        val others = listOf(fakeKvn(name = "java"), fakeKvn(name = "KVN-helper"))
        val (code, calls) = run(LinuxDaemonScriptlets.closeKvn(systemd), withWaits = true)
        assertEquals(0, code)
        kvns.forEach { assertFalse(running(it), "KVN $it is still running") }
        others.forEach { assertTrue(running(it), "$it was not KVN") }
        assertTrue(calls.count { it == "sleep 1" } < LinuxDaemonScriptlets.CLOSE_GRACE_SECONDS, "no full wait: $calls")
    }

    @Test
    fun aKvnThatIgnoresTermIsKilledAfterTheGracePeriod() {
        if (!canRun) return
        val kvn = fakeKvn(ignoreTerm = true)
        val (code, calls) = run(LinuxDaemonScriptlets.closeKvn(systemd), withWaits = true)
        assertEquals(0, code)
        assertEquals(LinuxDaemonScriptlets.CLOSE_GRACE_SECONDS, calls.count { it == "sleep 1" })
        assertFalse(running(kvn))
    }

    @Test
    fun aFailingWaitStillReachesTheKillUnderSetE() {
        if (!canRun) return
        val kvn = fakeKvn(ignoreTerm = true)
        val (code, calls) =
            run(
                "set -e\n" + LinuxDaemonScriptlets.closeKvn(systemd) + "\necho done",
                env = mapOf("SLEEP_EXIT" to "1"),
                withWaits = true,
            )
        assertEquals(0, code)
        assertEquals(listOf("sleep 1"), calls)
        assertFalse(running(kvn))
    }

    @Test
    fun withoutSystemdNothingRunsNotEvenTheClose() {
        if (!canRun) return
        // A chroot or --installroot with the host's /proc mounted: a close
        // there would end the host's KVN.
        val kvn = fakeKvn()
        val rpm = LinuxDaemonScriptlets.rpm(daemon.absolutePath, noSystemd)
        assertEquals(0 to emptyList(), run(rpm.pre, "2"))
        assertEquals(0 to emptyList(), run(rpm.preun, "0"))
        assertEquals(0 to emptyList(), run(rpm.posttrans))
        val (preinst, prerm, postinst) = debScripts(LinuxDaemonScriptlets.deb(daemon.absolutePath, noSystemd))
        assertEquals(0 to emptyList(), run(preinst, "upgrade", "0.4.0-400"))
        assertEquals(0 to emptyList(), run(prerm, "remove"))
        assertEquals(0 to emptyList(), run(postinst, "configure", ""))
        assertTrue(running(kvn))
    }

    // --- both -----------------------------------------------------------

    @Test
    fun theShippedScriptletsLookAtTheRealMachineWithEssentialTools() {
        val shipped = LinuxDaemonScriptlets.rpm("/opt/kvn/lib/app/resources/shoesd")
        for (script in listOf(shipped.pre, shipped.preun, shipped.posttrans)) {
            assertTrue("[ -d '/run/systemd/system' ]" in script, script)
            assertTrue("'/proc'/[0-9]*" in script, script)
            // procps is not essential on Debian.
            assertTrue("pkill" !in script && "pgrep" !in script, script)
        }
    }

    @Test
    fun everyScriptParses() {
        if (!canRun) return
        for (script in listOf(preinst, prerm, postinst, rpm.pre, rpm.preun, rpm.posttrans)) {
            val file = dir.resolve("parse.sh").apply { writeText(script) }
            val process = ProcessBuilder("/bin/sh", "-n", file.absolutePath).redirectErrorStream(true).start()
            val out = process.inputStream.readAllBytes().decodeToString()
            assertEquals(0, process.waitFor(), "$out\n$script")
        }
    }

    @Test
    fun eachFormatNamesItsAdministratorsGroup() {
        assertEquals("wheel", LinuxDaemonScriptlets.group("rpm"))
        assertEquals("sudo", LinuxDaemonScriptlets.group("deb"))
        assertTrue("--group wheel" in rpm.posttrans)
        assertTrue("--group sudo" in deb.postinst)
    }

    @Test
    fun shQuoteSurvivesAQuote() {
        assertEquals("'it'\\''s'", shQuote("it's"))
    }
}
