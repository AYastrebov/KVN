package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.inject.Inject

/**
 * Makes a finished MSI install `shoesd` as a service, update it on an
 * upgrade and remove it on uninstall, by adding two custom actions to the
 * MSI's database ([msiDaemonActions]).
 *
 * Without them the installer only copied files. The app then raised a second
 * UAC prompt on first launch to install the service — and uninstalling KVN
 * from Settings left a LocalSystem service running from
 * `%ProgramFiles%\shoesd`, with nothing left on the machine that offered to
 * remove it. The MSI is already elevated and already per-machine
 * (`ALLUSERS=1`), so it can run the bundled `shoesd install` and `shoesd
 * uninstall` itself, as the system, with no prompt of their own. The app's
 * own install and update prompts stay, for a machine where the installer's
 * attempt failed.
 *
 * Why the database and not jpackage's WiX: Compose hands jpackage a
 * `--resource-dir` it manages itself, so the template overrides jpackage
 * supports have nowhere to go, and a `main.wxs` override would pin a copy of
 * the JDK's template. An MSI is a database Windows can edit in place
 * (`WindowsInstaller.Installer`, from PowerShell), so this is the same
 * finished-artifact round trip [FixDaemonExecuteBitInLinuxPackage] makes for
 * the `.deb` and `.rpm`, without unpacking anything.
 *
 * Idempotent: a finalizer runs even when `packageMsi` was up to date, so an
 * MSI that already carries the actions is left alone.
 */
abstract class AddDaemonServiceToMsi
    @Inject
    constructor(
        private val execOperations: ExecOperations,
    ) : DefaultTask() {
        /**
         * Compose's `msi` output directory. `@Internal` for the reason given
         * on [FixDaemonExecuteBitInAppImage.appDir].
         */
        @get:Internal
        abstract val msiDir: DirectoryProperty

        @get:Input
        abstract val daemonBinaryName: Property<String>

        @TaskAction
        fun run() {
            // As in FixDaemonExecuteBitInLinuxPackage: a failed packageMsi may
            // leave nothing behind, and its own error is the one to read.
            val msis =
                msiDir.orNull
                    ?.asFile
                    ?.listFiles { f -> f.extension == "msi" }
                    .orEmpty()
            for (msi in msis) {
                val out = ByteArrayOutputStream()
                execOperations.exec {
                    commandLine(powershellCommand(msiDaemonActionsScript(msi.absolutePath, daemonBinaryName.get())))
                    standardOutput = out
                }
                val reply = out.toString().trim()
                check(reply.endsWith(MSI_ACTIONS_ADDED) || reply.endsWith(MSI_ACTIONS_PRESENT)) {
                    "Could not add the daemon's service actions to ${msi.name}:\n$reply"
                }
                logger.lifecycle("${msi.name}: ${reply.substringAfterLast('\n')}")
            }
        }
    }

/** One custom action the MSI gains: its row in `CustomAction` and in `InstallExecuteSequence`. */
internal data class MsiDaemonAction(
    val name: String,
    val verb: String,
    val condition: String,
    val sequence: Int,
) {
    /**
     * An executable that is one of the MSI's own installed files (18), run
     * deferred (1024) — inside the install script, where the file exists —
     * and without impersonation (2048), so as LocalSystem rather than as the
     * user who started the install. Its exit code is ignored (64): a daemon
     * that will not install must not roll back the app, which can still offer
     * the install itself, and one that will not uninstall must not leave KVN
     * impossible to remove.
     */
    val type: Int get() = EXE_FROM_FILE or RETURN_IGNORE or DEFERRED or NO_IMPERSONATE

    private companion object {
        const val EXE_FROM_FILE = 18
        const val RETURN_IGNORE = 64
        const val DEFERRED = 1024
        const val NO_IMPERSONATE = 2048
    }
}

/**
 * What the MSI runs, and when. Sequence numbers sit in the gaps jpackage's
 * own table leaves (`InstallInitialize` 1500, `ProcessComponents` 1600,
 * `InstallFiles` 4000, `CreateShortcuts` 4500, `WriteRegistryValues` 5000):
 *
 *  - **install** after `InstallFiles`, on anything but a removal — a first
 *    install, a repair, and the new side of an upgrade. Over a running
 *    service `shoesd install` stops it (reverting any session), replaces the
 *    binary and starts it again, so an upgrade of KVN is an upgrade of the
 *    daemon too.
 *  - **uninstall** before `RemoveFiles` deletes the binary it runs from, and
 *    only on a real removal: the old side of an upgrade is a removal too, but
 *    with `UPGRADINGPRODUCTCODE` set, and uninstalling there would take the
 *    service down only for the new side to put it back.
 */
internal val msiDaemonActions: List<MsiDaemonAction> =
    listOf(
        MsiDaemonAction(
            "KvnUninstallDaemon",
            "uninstall",
            """REMOVE~="ALL" AND NOT UPGRADINGPRODUCTCODE""",
            UNINSTALL_SEQUENCE,
        ),
        MsiDaemonAction("KvnInstallDaemon", "install", """NOT REMOVE~="ALL"""", INSTALL_SEQUENCE),
    )

/** Between `InstallInitialize` (1500) and `ProcessComponents` (1600). */
private const val UNINSTALL_SEQUENCE = 1550

/**
 * Between `InstallFiles` (4000) and `WriteRegistryValues` (5000), clear of
 * `CreateShortcuts`, which jpackage puts at 4500 once `menu`/`shortcut` are set.
 */
private const val INSTALL_SEQUENCE = 4600

/**
 * The MSI tasks, on a Windows host only: they get [AddDaemonServiceToMsi]
 * rather than an execute-bit fix, since an MSI has no mode to lose.
 */
internal fun msiPackagingTargets(osName: String): List<DesktopPackagingTarget> =
    if (osName.startsWith("Windows")) {
        listOf(
            DesktopPackagingTarget("packageMsi", ComposeBuildType.DEBUG, format = "msi"),
            DesktopPackagingTarget("packageReleaseMsi", ComposeBuildType.RELEASE, format = "msi"),
        )
    } else {
        emptyList()
    }

/** The script's last line when it added the actions. */
internal const val MSI_ACTIONS_ADDED = "KVN-MSI: daemon service actions added"

/** The script's last line when the MSI already had them. */
internal const val MSI_ACTIONS_PRESENT = "KVN-MSI: daemon service actions already present"

/**
 * The PowerShell that edits [msiPath] in place. `WindowsInstaller.Installer`
 * has no type library PowerShell can bind to, so every call goes through
 * `InvokeMember`. The daemon is found by its long file name in the `File`
 * table (`SHORT~1.EXE|shoesd.exe`), and must be there exactly once: the
 * actions run it by that row's key.
 */
internal fun msiDaemonActionsScript(
    msiPath: String,
    daemonBinaryName: String,
): String {
    // Every statement is a single-quoted PowerShell literal, so the SQL's own
    // quotes -- and the conditions' double quotes -- need no PowerShell
    // escaping beyond psLiteral's. The daemon's File key is the one value
    // known only at run time.
    val inserts =
        msiDaemonActions.joinToString("\n") { action ->
            val customAction =
                psLiteral(
                    "INSERT INTO `CustomAction` (`Action`, `Type`, `Source`, `Target`) " +
                        "VALUES ('${action.name}', ${action.type}, '",
                ) + " + ${'$'}key + " + psLiteral("', '${action.verb}')")
            val sequence =
                psLiteral(
                    "INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) " +
                        "VALUES ('${action.name}', '${action.condition}', ${action.sequence})",
                )
            "Exec ($customAction)\nExec $sequence"
        }
    val existing =
        psLiteral("SELECT `Action`, `Type` FROM `CustomAction` WHERE `Action` = '${msiDaemonActions.first().name}'")
    val msi = psLiteral(msiPath)
    val daemon = psLiteral(daemonBinaryName)
    val d = "$"
    return """
        ${d}ErrorActionPreference = 'Stop'
        ${d}ProgressPreference = 'SilentlyContinue'
        function Call(${d}target, ${d}name, ${d}kind, ${d}arguments) {
            ${d}target.GetType().InvokeMember(${d}name, ${d}kind, ${d}null, ${d}target, ${d}arguments)
        }
        ${d}installer = New-Object -ComObject WindowsInstaller.Installer
        # 1: msiOpenDatabaseModeTransact -- nothing is written until Commit.
        ${d}db = Call ${d}installer 'OpenDatabase' 'InvokeMethod' @($msi, 1)
        function Rows(${d}sql) {
            ${d}view = Call ${d}db 'OpenView' 'InvokeMethod' @(${d}sql)
            Call ${d}view 'Execute' 'InvokeMethod' ${d}null | Out-Null
            while (${d}null -ne (${d}rec = Call ${d}view 'Fetch' 'InvokeMethod' ${d}null)) {
                ,@((Call ${d}rec 'StringData' 'GetProperty' @(1)), (Call ${d}rec 'StringData' 'GetProperty' @(2)))
            }
            Call ${d}view 'Close' 'InvokeMethod' ${d}null | Out-Null
        }
        function Exec(${d}sql) {
            ${d}view = Call ${d}db 'OpenView' 'InvokeMethod' @(${d}sql)
            Call ${d}view 'Execute' 'InvokeMethod' ${d}null | Out-Null
            Call ${d}view 'Close' 'InvokeMethod' ${d}null | Out-Null
        }
        if (@(Rows $existing).Count -gt 0) {
            '$MSI_ACTIONS_PRESENT'
            exit 0
        }
        ${d}daemons = @(Rows 'SELECT `File`, `FileName` FROM `File`' |
            Where-Object { (${d}_[1] -split '\|')[-1] -eq $daemon })
        if (${d}daemons.Count -ne 1) {
            throw ('expected one ' + $daemon + ' in the File table, found ' + ${d}daemons.Count)
        }
        ${d}key = ${d}daemons[0][0]
        __INSERTS__
        Call ${d}db 'Commit' 'InvokeMethod' ${d}null | Out-Null
        '$MSI_ACTIONS_ADDED'
        """.trimIndent().replace("__INSERTS__", inserts)
}

/** A single-quoted PowerShell literal: only `'` is special inside one, and it doubles. */
internal fun psLiteral(value: String): String = "'" + value.replace("'", "''") + "'"

/**
 * The command line that runs [script], as `-EncodedCommand`: an argument with
 * double quotes inside survives `ProcessBuilder`'s Windows quoting only that
 * way (the reason `UacElevation` gives in `desktopApp`).
 */
internal fun powershellCommand(script: String): List<String> =
    listOf(
        "powershell.exe",
        "-NoProfile",
        "-NonInteractive",
        "-ExecutionPolicy",
        "Bypass",
        "-EncodedCommand",
        Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE)),
    )
