package com.github.kvn.gradle

/**
 * What the `.deb` and `.rpm` add to jpackage's maintainer scripts so that the
 * package, not the app, installs, updates and removes `shoesd` — the Linux
 * counterpart of [msiDaemonActions].
 *
 * Without them a package only copied files. The app then raised a second
 * password prompt on first launch (`pkexec shoesd install`), and removing KVN
 * left a root service running from `/usr/local/libexec/shoesd` with nothing on
 * the machine that offered to remove it. The package manager is already root,
 * so it runs the bundled `shoesd install` and `shoesd uninstall` itself — the
 * one install path every OS shares, which writes the unit and relabels for
 * SELinux. The app's own prompts stay, for a machine where this failed.
 *
 * Three rules hold for every line here, each pinned by `LinuxDaemonScriptletsTest`:
 *
 *  - **Nothing fails the package.** A daemon that will not install must not
 *    stop KVN installing, and one that will not uninstall must not make KVN
 *    impossible to remove — the MSI's ignored exit codes. jpackage's deb
 *    scripts run under `set -e`, so every command that can fail is the
 *    condition of an `if` or ends in `||`.
 *  - **Nothing runs without systemd.** `dnf --installroot`, `debootstrap` and
 *    container image builds install packages with no service manager running;
 *    `shoesd install` would fail there at `systemctl`, after copying itself
 *    into place.
 *  - **KVN is closed before anything is replaced or removed.** A running KVN
 *    holds the daemon's status streams open and the daemon finishes a stop only
 *    once its clients have gone (`docs/shoes-upstream-issues.md` §12), and an
 *    upgrade would swap the jars under a live JVM.
 */
internal object LinuxDaemonScriptlets {
    /**
     * Opens every block this adds. [FixDaemonExecuteBitInLinuxPackage] looks
     * for it to leave an already-fixed package alone: a finalizer runs even
     * when the package task was up to date.
     */
    const val MARKER = "# KVN: the shoesd daemon"

    /** How long a KVN gets to exit on SIGTERM before it is killed. */
    const val CLOSE_GRACE_SECONDS = 5

    /**
     * The group whose members may reach the daemon's control socket.
     *
     * `shoesd install` works it out from `PKEXEC_UID` or `SUDO_UID`, and a
     * maintainer script has neither for certain: GNOME Software, KDE Discover
     * and PackageKit set neither, and with neither set the install refuses
     * ("cannot tell who asked for this install"). So it is named, as the
     * administrators' group of the distributions each format serves — the
     * rule the app's own install follows, only administrators reach the
     * daemon. A group that does not exist fails `shoesd install` before it
     * writes anything, and the app's prompt is the fallback.
     */
    fun group(format: String): String =
        when (format) {
            "rpm" -> "wheel"
            "deb" -> "sudo"
            else -> error("unknown format $format")
        }

    /**
     * Ends every running KVN, every user's: `TERM`, up to [CLOSE_GRACE_SECONDS]
     * for it to go, then `KILL`.
     *
     * Found by each process's name in `/proc/<pid>/comm`, exactly `KVN`: the
     * jpackage launcher `/opt/kvn/bin/KVN` loads the JVM in its own process, so
     * the name is `KVN`, never `java`. Not `pkill`: procps is not essential on
     * Debian, the deb cannot depend on it before its `preinst` runs, and
     * without it the close would do nothing and the daemon's stop would wait
     * on a live KVN. `cat` is essential and `kill` is the shell's own. A
     * process's name, not its command line, so the shell running this is
     * never a match.
     *
     * Behind the systemd check like the daemon's lines: a chroot or `dnf
     * --installroot` with the host's `/proc` mounted sees the *host's*
     * processes, and upgrading the image's KVN would end the host's.
     */
    fun closeKvn(host: ScriptletHost = ScriptletHost()): String =
        "if [ -d ${shQuote(host.systemdDir)} ]; then\n${indent(endKvn(host), "  ")}\nfi"

    /**
     * [closeKvn]'s body, unguarded. Every command that can fail is an `if`
     * condition or ends in `||`, `sleep` included: under `set -e` a failed
     * wait would otherwise abort the script before the `KILL`. Liveness is
     * `kill -0`, not the `/proc` entry, so the same lines run against a test's
     * own children. Variables carry a `kvn_` prefix: they share the
     * maintainer script with jpackage's lines.
     */
    private fun endKvn(host: ScriptletHost): String =
        """
        kvn_pids=
        for kvn_d in ${shQuote(host.procDir)}/[0-9]*; do
          if [ "${'$'}(cat "${'$'}kvn_d/comm" 2>/dev/null || true)" = KVN ]; then kvn_pids="${'$'}kvn_pids ${'$'}{kvn_d##*/}"; fi
        done
        if [ -n "${'$'}kvn_pids" ]; then
          kill -TERM ${'$'}kvn_pids 2>/dev/null || true
          for _ in ${(1..CLOSE_GRACE_SECONDS).joinToString(" ")}; do
            kvn_alive=
            for kvn_p in ${'$'}kvn_pids; do
              if kill -0 "${'$'}kvn_p" 2>/dev/null; then kvn_alive="${'$'}kvn_alive ${'$'}kvn_p"; fi
            done
            kvn_pids=${'$'}kvn_alive
            if [ -z "${'$'}kvn_pids" ]; then break; fi
            sleep 1 || break
          done
          if [ -n "${'$'}kvn_pids" ]; then kill -KILL ${'$'}kvn_pids 2>/dev/null || true; fi
        fi
        """.trimIndent()

    /**
     * Installs or updates the daemon from the package's own copy. Over a
     * running daemon `shoesd install` stops it — reverting its session —
     * replaces the binary and starts it again, so upgrading KVN upgrades the
     * daemon too and the app never has to offer the update afterwards.
     *
     * KVN is closed again first, right before: the close before the files
     * were replaced can be long past. dpkg can unpack a package and configure
     * it later (`dpkg --unpack`, or an interrupted run finished by `dpkg
     * --configure -a`), and a KVN started in between would hold the daemon's
     * streams open while `install` restarts it (§12).
     */
    fun installDaemon(
        daemonPath: String,
        format: String,
        host: ScriptletHost = ScriptletHost(),
    ): String =
        "if [ -d ${shQuote(host.systemdDir)} ] && [ -x ${shQuote(daemonPath)} ]; then\n" +
            indent(endKvn(host), "  ") + "\n" +
            """
            |  ${shQuote(daemonPath)} install --group ${group(format)} ||
            |    echo "KVN: shoesd was not installed; KVN will offer to install it when it starts" >&2
            |fi
            """.trimMargin()

    /**
     * Stops the daemon — SIGTERM, so it reverts its routes and DNS by the
     * path a shutdown takes — and deletes its unit and binary. Run while the
     * package's copy still exists, before its files are removed.
     */
    fun uninstallDaemon(
        daemonPath: String,
        host: ScriptletHost = ScriptletHost(),
    ): String =
        """
        if [ -d ${shQuote(host.systemdDir)} ] && [ -x ${shQuote(daemonPath)} ]; then
          ${shQuote(daemonPath)} uninstall ||
            echo "KVN: shoesd was not fully removed; see journalctl -u shoesd" >&2
        fi
        """.trimIndent()

    /**
     * The rpm's additions, by scriptlet. On an upgrade RPM runs the new
     * package's `%pre` (`$1` is 2 or more), installs its files and runs its
     * `%post`, then the *old* package's `%preun` and `%postun` (`$1` is 1),
     * and last the new package's `%posttrans`:
     *
     *  - `%pre`, upgrade only: close KVN before its files are replaced.
     *  - `%preun`, real removal only (`$1` is 0): close KVN, uninstall the
     *    daemon while its binary is still there. On an upgrade this is the old
     *    package's scriptlet running, and the daemon has to stay.
     *  - `%posttrans`: install the daemon. Not `%post`: the old package's
     *    scriptlets run after that one, and nothing they do should come after
     *    the install. `%posttrans` takes no argument, so it also runs on a
     *    reinstall, which reinstalls the daemon from the package's copy: wanted.
     */
    fun rpm(
        daemonPath: String,
        host: ScriptletHost = ScriptletHost(),
    ): RpmScriptlets =
        RpmScriptlets(
            pre = block("""if [ "$1" -ge 2 ]; then""", closeKvn(host)),
            preun =
                block(
                    """if [ "$1" = 0 ]; then""",
                    closeKvn(host),
                    uninstallDaemon(daemonPath, host),
                ),
            posttrans = "$MARKER\n${installDaemon(daemonPath, "rpm", host)}",
        )

    /**
     * The deb's additions, by maintainer script, from `deb-*(5)` and Debian
     * Policy §6:
     *
     *  - `preinst upgrade`: close KVN before its files are replaced.
     *  - `prerm remove`: close KVN and uninstall the daemon. Not on `upgrade`,
     *    the old package's prerm on the way to a newer one.
     *  - `postinst configure`, the last step of an install or an upgrade:
     *    install the daemon. And `postinst abort-remove`, which dpkg runs when a
     *    removal fails after `prerm remove` — the daemon that prerm uninstalled
     *    comes back with the package, as the MSI's rollback puts it back.
     */
    fun deb(
        daemonPath: String,
        host: ScriptletHost = ScriptletHost(),
    ): DebScriptlets =
        DebScriptlets(
            preinst = block("""if [ "$1" = upgrade ]; then""", closeKvn(host)),
            prerm =
                block(
                    """if [ "$1" = remove ]; then""",
                    closeKvn(host),
                    uninstallDaemon(daemonPath, host),
                ),
            postinst =
                "$MARKER\ncase \"$1\" in\n  configure|abort-remove)\n" +
                    indent(installDaemon(daemonPath, "deb", host), "    ") + "\n    ;;\nesac",
        )

    /**
     * [script], a jpackage maintainer script, with [addition] after its
     * `package_type=deb` line: past the shebang and `set -e`, ahead of
     * jpackage's own `case`, which exits on an argument it does not list. An
     * already-fixed script comes back unchanged.
     */
    fun intoDebScript(
        script: String,
        addition: String,
    ): String {
        if (MARKER in script) return script
        val lines = script.lines()
        val at = lines.indexOfFirst { it.trim() == DEB_ANCHOR }
        check(at >= 0) { "jpackage's script has no `$DEB_ANCHOR` line to add the daemon's lines after:\n$script" }
        return (lines.take(at + 1) + "" + addition.lines() + lines.drop(at + 1)).joinToString("\n")
    }

    /**
     * The rpmrebuild spec filter: jpackage's `%preun` menu removal guarded
     * ([GUARD_PREUN_MENU_UNINSTALL]), [pre] and [preun] read in at the top of
     * their scriptlets with sed's `r`, and a `%posttrans` section appended —
     * sections may come in any order, and jpackage writes no `%posttrans` of
     * its own. The files hold the [RpmScriptlets] text; `r` takes the rest of
     * its expression as a file name, so the names need no escaping inside it.
     */
    fun rpmSpecFilter(
        pre: String,
        preun: String,
        posttrans: String,
    ): String =
        "$GUARD_PREUN_MENU_UNINSTALL -e ${shQuote("/^%pre -p /r $pre")} -e ${shQuote("/^%preun -p /r $preun")}\n" +
            "cat ${shQuote(posttrans)}\n"

    private const val DEB_ANCHOR = "package_type=deb"
}

private fun block(
    condition: String,
    vararg body: String,
): String = "${LinuxDaemonScriptlets.MARKER}\n$condition\n" + body.joinToString("\n") { indent(it, "  ") } + "\nfi"

private fun indent(
    text: String,
    by: String,
): String = text.lines().joinToString("\n") { by + it }

/**
 * Where a maintainer script looks at the machine it runs on. The defaults are
 * the real paths; the tests point both elsewhere.
 *
 * [systemdDir] exists only while systemd is the running service manager
 * (`sd_booted(3)`), and every block checks it first. [procDir] is where KVN's
 * processes are found by name ([LinuxDaemonScriptlets.closeKvn]).
 */
internal data class ScriptletHost(
    val systemdDir: String = "/run/systemd/system",
    val procDir: String = "/proc",
)

/** The rpm's scriptlet bodies; see [LinuxDaemonScriptlets.rpm]. `%posttrans` comes with no section header. */
internal data class RpmScriptlets(
    val pre: String,
    val preun: String,
    val posttrans: String,
) {
    /** The `%posttrans` section as it is appended to the spec. */
    val posttransSection: String get() = "\n%posttrans -p /bin/sh\n$posttrans\n"
}

/** The deb's additions; see [LinuxDaemonScriptlets.deb]. */
internal data class DebScriptlets(
    val preinst: String,
    val prerm: String,
    val postinst: String,
)

/** A single-quoted POSIX shell word: only `'` is special inside one, and it is closed, escaped and reopened. */
internal fun shQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
