package com.github.kvn.gradle

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The maintainer scripts run once per install, upgrade and removal on a
 * tester's machine and nowhere else, so these run them here: with `pkill`,
 * `pgrep`, `sleep` and the daemon replaced by stubs that log what they were
 * asked to do. A wrong argument guard uninstalls the daemon in the middle of
 * an upgrade; a failed command under jpackage's `set -e` fails the package; a
 * missing close leaves the daemon's stop waiting on a running KVN.
 *
 * Skipped on a host with no `/bin/sh` (Windows). Whether systemd is running
 * is a directory the scripts are pointed at — [systemd], which exists, or
 * [noSystemd], which does not — so both answers run on any host.
 */
class LinuxDaemonScriptletsTest {
    private val dir: File = Files.createTempDirectory("kvn-scriptlets").toFile()
    private val log = dir.resolve("log")
    private val daemon = dir.resolve("shoes d's") // a space and a quote, to exercise shQuote

    private val systemd = dir.resolve("run-systemd-system").apply { mkdirs() }.absolutePath
    private val noSystemd = dir.resolve("no-such-dir").absolutePath
    private val hasShell = File("/bin/sh").canExecute()

    /** The stubs: each appends its argv to [log]. Exit codes come from the environment. */
    init {
        val bin = dir.resolve("bin").apply { mkdirs() }
        stub(bin.resolve("pkill"), "pkill", "\${PKILL_EXIT:-1}")
        stub(bin.resolve("pgrep"), "pgrep", "\${PGREP_EXIT:-1}")
        stub(bin.resolve("sleep"), "sleep", "0")
        stub(daemon, "shoesd", "\${DAEMON_EXIT:-0}")
    }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun stub(
        file: File,
        name: String,
        exit: String,
    ) {
        file.writeText("#!/bin/sh\necho \"$name \$*\" >> '${log.absolutePath}'\nexit $exit\n")
        file.setExecutable(true)
    }

    /** Runs [script] with [args] and returns its exit code and the stubs' log. */
    private fun run(
        script: String,
        vararg args: String,
        env: Map<String, String> = emptyMap(),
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
        return code to (if (log.isFile) log.readLines() else emptyList())
    }

    private fun daemonCall(vararg argv: String): List<String> = listOf("shoesd " + argv.joinToString(" "))

    /** What closing KVN logs when none is running: one `pkill`, which finds nothing. */
    private val close = listOf("pkill -TERM -x KVN")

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
        if (!hasShell) return
        assertEquals(0 to close, run(preinst, "upgrade", "0.4.0-400"))
        assertEquals(0 to emptyList(), run(prerm, "upgrade", "0.4.0-401"))
        // Closed again right before the install: configure can come long after unpack.
        assertEquals(0 to close + daemonCall("install", "--group", "sudo"), run(postinst, "configure", "0.4.0-400"))
    }

    @Test
    fun aFirstDebInstallClosesNothingAndInstallsTheDaemon() {
        if (!hasShell) return
        assertEquals(0 to emptyList(), run(preinst, "install"))
        assertEquals(0 to close + daemonCall("install", "--group", "sudo"), run(postinst, "configure", ""))
    }

    @Test
    fun aDebRemovalClosesKvnAndUninstallsTheDaemonAndAFailedOnePutsItBack() {
        if (!hasShell) return
        assertEquals(0 to close + daemonCall("uninstall"), run(prerm, "remove"))
        assertEquals(0 to close + daemonCall("install", "--group", "sudo"), run(postinst, "abort-remove"))
    }

    @Test
    fun aDaemonThatFailsNeverFailsTheDebUnderSetE() {
        if (!hasShell) return
        val failing = mapOf("DAEMON_EXIT" to "1")
        // The daemon was called and failed, not skipped.
        assertEquals(
            0 to close + daemonCall("install", "--group", "sudo"),
            run(postinst, "configure", "", env = failing),
        )
        assertEquals(0 to close + daemonCall("uninstall"), run(prerm, "remove", env = failing))
    }

    // --- rpm ------------------------------------------------------------

    private val rpm = LinuxDaemonScriptlets.rpm(daemon.absolutePath, systemd)

    @Test
    fun anRpmUpgradeClosesKvnAndReinstallsTheDaemonAndNeverUninstallsIt() {
        if (!hasShell) return
        assertEquals(0 to close, run(rpm.pre, "2"))
        // The old package's %preun on an upgrade.
        assertEquals(0 to emptyList(), run(rpm.preun, "1"))
        assertEquals(0 to close + daemonCall("install", "--group", "wheel"), run(rpm.posttrans))
    }

    @Test
    fun aFirstRpmInstallClosesNothing() {
        if (!hasShell) return
        assertEquals(0 to emptyList(), run(rpm.pre, "1"))
    }

    @Test
    fun anRpmRemovalClosesKvnThenUninstallsTheDaemon() {
        if (!hasShell) return
        assertEquals(0 to close + daemonCall("uninstall"), run(rpm.preun, "0"))
        val failing = mapOf("DAEMON_EXIT" to "1")
        assertEquals(0 to close + daemonCall("uninstall"), run(rpm.preun, "0", env = failing))
        assertEquals(0 to close + daemonCall("install", "--group", "wheel"), run(rpm.posttrans, env = failing))
    }

    @Test
    fun withoutSystemdNothingRunsNotEvenTheClose() {
        if (!hasShell) return
        // A chroot or --installroot with the host's /proc mounted: a pkill
        // there would end the host's KVN.
        val running = mapOf("PKILL_EXIT" to "0", "PGREP_EXIT" to "0")
        val rpm = LinuxDaemonScriptlets.rpm(daemon.absolutePath, noSystemd)
        assertEquals(0 to emptyList(), run(rpm.pre, "2", env = running))
        assertEquals(0 to emptyList(), run(rpm.preun, "0", env = running))
        assertEquals(0 to emptyList(), run(rpm.posttrans, env = running))
        val (preinst, prerm, postinst) = debScripts(LinuxDaemonScriptlets.deb(daemon.absolutePath, noSystemd))
        assertEquals(0 to emptyList(), run(preinst, "upgrade", "0.4.0-400", env = running))
        assertEquals(0 to emptyList(), run(prerm, "remove", env = running))
        assertEquals(0 to emptyList(), run(postinst, "configure", "", env = running))
    }

    @Test
    fun theShippedScriptletsCheckTheRealSystemdDirectory() {
        val shipped = LinuxDaemonScriptlets.rpm("/opt/kvn/lib/app/resources/shoesd")
        for (script in listOf(shipped.pre, shipped.preun, shipped.posttrans)) {
            assertTrue("[ -d '/run/systemd/system' ]" in script, script)
        }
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
        if (!hasShell) return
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

    // --- both -----------------------------------------------------------

    @Test
    fun closingWaitsForKvnThenKillsIt() {
        if (!hasShell) return
        // pkill signalled something and pgrep keeps finding it.
        val (code, calls) =
            run(
                LinuxDaemonScriptlets.closeKvn(systemd),
                env =
                    mapOf(
                        "PKILL_EXIT" to "0",
                        "PGREP_EXIT" to "0",
                    ),
            )
        assertEquals(0, code)
        assertEquals(close, calls.take(1))
        assertEquals(LinuxDaemonScriptlets.CLOSE_GRACE_SECONDS, calls.count { it == "sleep 1" })
        assertEquals("pkill -KILL -x KVN", calls.last())
        // Never -f: it matches command lines, the shell running this among them.
        assertTrue(calls.filter { it.startsWith("p") }.all { " -x KVN" in it && " -f" !in it }, "$calls")
    }

    @Test
    fun closingStopsWaitingOnceKvnHasGone() {
        if (!hasShell) return
        assertEquals(
            close + "pgrep -x KVN" + "pkill -KILL -x KVN",
            run(
                LinuxDaemonScriptlets.closeKvn(systemd),
                env =
                    mapOf(
                        "PKILL_EXIT" to "0",
                    ),
            ).second,
        )
    }

    @Test
    fun everyScriptParses() {
        if (!hasShell) return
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
