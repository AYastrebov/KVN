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
     * Present only while systemd is the running service manager
     * (`sd_booted(3)`). Every block checks it first; a parameter only so the
     * tests can run both answers on any host.
     */
    const val SYSTEMD_RUNTIME_DIR = "/run/systemd/system"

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
     * for it to go, then `KILL`. Matched on the process name, exactly
     * (`-x`): the jpackage launcher `/opt/kvn/bin/KVN` loads the JVM in its
     * own process, so the name is `KVN`, never `java`. Never `-f`, which
     * matches command lines — a shell running this script among them. A
     * missing `pkill` (a minimal Debian has no procps) closes nothing and
     * carries on, like any other failure here.
     *
     * Behind the systemd check like the daemon's lines: a chroot or `dnf
     * --installroot` with the host's `/proc` mounted sees the *host's*
     * processes, and upgrading the image's KVN would end the host's.
     */
    fun closeKvn(systemdDir: String = SYSTEMD_RUNTIME_DIR): String =
        "if [ -d ${shQuote(systemdDir)} ]; then\n${indent(endKvn(), "  ")}\nfi"

    /** [closeKvn]'s body, unguarded. */
    private fun endKvn(): String =
        """
        if pkill -TERM -x KVN 2>/dev/null; then
          for _ in ${(1..CLOSE_GRACE_SECONDS).joinToString(" ")}; do
            pgrep -x KVN >/dev/null 2>&1 || break
            sleep 1
          done
          pkill -KILL -x KVN 2>/dev/null || true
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
        systemdDir: String = SYSTEMD_RUNTIME_DIR,
    ): String =
        "if [ -d ${shQuote(systemdDir)} ] && [ -x ${shQuote(daemonPath)} ]; then\n" +
            indent(endKvn(), "  ") + "\n" +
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
        systemdDir: String = SYSTEMD_RUNTIME_DIR,
    ): String =
        """
        if [ -d ${shQuote(systemdDir)} ] && [ -x ${shQuote(daemonPath)} ]; then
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
        systemdDir: String = SYSTEMD_RUNTIME_DIR,
    ): RpmScriptlets =
        RpmScriptlets(
            pre = block("""if [ "$1" -ge 2 ]; then""", closeKvn(systemdDir)),
            preun =
                block(
                    """if [ "$1" = 0 ]; then""",
                    closeKvn(systemdDir),
                    uninstallDaemon(daemonPath, systemdDir),
                ),
            posttrans = "$MARKER\n${installDaemon(daemonPath, "rpm", systemdDir)}",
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
        systemdDir: String = SYSTEMD_RUNTIME_DIR,
    ): DebScriptlets =
        DebScriptlets(
            preinst = block("""if [ "$1" = upgrade ]; then""", closeKvn(systemdDir)),
            prerm =
                block(
                    """if [ "$1" = remove ]; then""",
                    closeKvn(systemdDir),
                    uninstallDaemon(daemonPath, systemdDir),
                ),
            postinst =
                "$MARKER\ncase \"$1\" in\n  configure|abort-remove)\n" +
                    indent(installDaemon(daemonPath, "deb", systemdDir), "    ") + "\n    ;;\nesac",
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
