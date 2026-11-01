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
 * upgrade and remove it on uninstall, and close a running KVN before any of
 * that, by adding custom actions to the MSI's database ([msiDaemonActions]).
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

/**
 * One custom action the MSI gains: its row in `CustomAction` and in
 * `InstallExecuteSequence`. A [source] of [DAEMON_FILE] stands for the
 * daemon's key in the `File` table, known only once the MSI is open.
 */
internal data class MsiAction(
    val name: String,
    val type: Int,
    val source: String,
    val target: String,
    val condition: String,
    val sequence: Int,
)

/** [MsiAction.source]'s placeholder for the daemon's `File` key. */
internal const val DAEMON_FILE = "<daemon>"

/**
 * An executable that is one of the MSI's own installed files (18), run
 * deferred (1024) — inside the install script, where the file exists — and
 * without impersonation (2048), so as LocalSystem rather than as the user who
 * started the install. Its exit code is ignored (64): a daemon that will not
 * install must not roll back the app, which can still offer the install
 * itself, and one that will not uninstall must not leave KVN impossible to
 * remove.
 */
internal const val DAEMON_EXE_TYPE = 18 or 64 or 1024 or 2048

/**
 * [DAEMON_EXE_TYPE] run only if the install script is rolled back (256): the
 * compensation for one of the daemon actions, scheduled just before it so a
 * rollback, which runs the script backwards, reaches it after undoing the
 * action's successors and while the binary is still on disk.
 */
internal const val DAEMON_EXE_ROLLBACK_TYPE = DAEMON_EXE_TYPE or 256

/** Sets a property to formatted text (51), immediately. */
private const val SET_PROPERTY_TYPE = 51

/**
 * A function in a DLL from the `Binary` table (1), immediately, its result
 * checked: a failure ends the install there.
 */
private const val BINARY_DLL_TYPE = 1

/**
 * What KVN's installer closes before it starts: every running KVN, and if
 * one will not close, the install itself — before anything is replaced.
 *
 * Restart Manager asks a running KVN to close and KVN does not — a close
 * request hides it to the tray, by design — so an upgrade or an uninstall
 * with KVN open stopped at "The setup was unable to automatically close all
 * requested applications", then wanted a reboot to replace the files in use.
 * Worse, a running KVN holds the daemon's status streams open, and the daemon
 * finishes a stop only once its clients have gone, so `shoesd install` timed
 * out waiting for the old service to stop. Closing KVN first answers both;
 * the tunnel, which the daemon owns, is not KVN's to lose.
 *
 * Through WiX's own quiet-exec action, which jpackage's MSI already carries
 * as the `WixCA` binary, so no console window flashes up in the user's
 * session. Before `RemoveExistingProducts` (798), because on an upgrade that
 * is where the old version's files are checked; after `FindRelatedProducts`,
 * which sets `JP_UPGRADABLE_FOUND`.
 *
 * An immediate action runs as the user who started the install, so it can
 * stop only that user's unelevated KVN — not one running elevated, nor one
 * in another user's session, both of which hold the same files. Carrying on
 * past those would be the files-in-use failure again, so the command then
 * checks for any `KVN.exe` left, in any session (a process's name is visible
 * across sessions even where its owner is not), and fails if there is one;
 * the action's result is checked, and the install stops before anything
 * has been replaced. Windows' message for it is generic ("a program run as
 * part of the setup did not finish as expected"); the tester guide says to
 * quit KVN everywhere and run setup again.
 */
private val closeApp: List<MsiAction> =
    listOf(
        MsiAction(
            "KvnCloseAppCommand",
            SET_PROPERTY_TYPE,
            "WixQuietExecCmdLine",
            "\"[SystemFolder]WindowsPowerShell\\v1.0\\powershell.exe\" -NoProfile -NonInteractive -Command \"" +
                "Get-Process -Name KVN -ErrorAction SilentlyContinue | Stop-Process -Force -PassThru " +
                "-ErrorAction SilentlyContinue | Wait-Process -Timeout 10 -ErrorAction SilentlyContinue; " +
                // Explicit codes: the last command's error state would
                // otherwise decide, and "nothing was running" read as a
                // failure on every ordinary install.
                "if (Get-Process -Name KVN -ErrorAction SilentlyContinue) { exit 1 }; exit 0\"",
            CLOSE_APP_CONDITION,
            CLOSE_APP_SEQUENCE,
        ),
        MsiAction(
            "KvnCloseApp",
            BINARY_DLL_TYPE,
            "WixCA",
            "WixQuietExec",
            CLOSE_APP_CONDITION,
            CLOSE_APP_SEQUENCE + 1,
        ),
    )

/** A KVN already installed — a repair or removal — or an older one being upgraded. */
private const val CLOSE_APP_CONDITION = "Installed OR JP_UPGRADABLE_FOUND"

/** After `ValidateProductID` (700), before `RemoveExistingProducts` (798). */
private const val CLOSE_APP_SEQUENCE = 760

/**
 * What the MSI runs, and when. Sequence numbers sit in the gaps jpackage's
 * own table leaves (`InstallInitialize` 1500, `ProcessComponents` 1600,
 * `InstallFiles` 4000, `CreateShortcuts` 4500, `WriteRegistryValues` 5000):
 *
 *  - **close KVN** first ([closeApp]).
 *  - **install** after `InstallFiles`, on anything but a removal — a first
 *    install, a repair, and the new side of an upgrade. Over a running
 *    service `shoesd install` stops it (reverting any session), replaces the
 *    binary and starts it again, so an upgrade of KVN is an upgrade of the
 *    daemon too.
 *  - **uninstall** before `RemoveFiles` deletes the binary it runs from, and
 *    only on a real removal: the old side of an upgrade is a removal too, but
 *    with `UPGRADINGPRODUCTCODE` set, and uninstalling there would take the
 *    service down only for the new side to put it back.
 *
 * Each daemon action has a rollback twin. MSI undoes its own changes when an
 * install fails or is cancelled late, but not what an executable did: without
 * them a failed first install left a LocalSystem service behind for an app
 * that was gone, and a failed removal put KVN back without its service.
 *
 *  - Rolling back an **install** uninstalls the service — only if there was
 *    none before ([SHOESD_SERVICE_PROPERTY], read by `AppSearch`). An upgrade,
 *    or a service installed some other way, is left as `install` left it,
 *    updated to the bundled version: deleting a service this install did not
 *    create would be worse than leaving it newer than the app.
 *  - Rolling back an **uninstall** installs the service again from the
 *    bundled binary, which the rollback has restored by then.
 */
internal val msiDaemonActions: List<MsiAction> =
    closeApp +
        listOf(
            MsiAction(
                "KvnUninstallDaemonRollback",
                DAEMON_EXE_ROLLBACK_TYPE,
                DAEMON_FILE,
                "install",
                UNINSTALL_CONDITION,
                UNINSTALL_SEQUENCE - 1,
            ),
            MsiAction(
                "KvnUninstallDaemon",
                DAEMON_EXE_TYPE,
                DAEMON_FILE,
                "uninstall",
                UNINSTALL_CONDITION,
                UNINSTALL_SEQUENCE,
            ),
            MsiAction(
                "KvnInstallDaemonRollback",
                DAEMON_EXE_ROLLBACK_TYPE,
                DAEMON_FILE,
                "uninstall",
                "$INSTALL_CONDITION AND NOT $SHOESD_SERVICE_PROPERTY",
                INSTALL_SEQUENCE - 1,
            ),
            MsiAction("KvnInstallDaemon", DAEMON_EXE_TYPE, DAEMON_FILE, "install", INSTALL_CONDITION, INSTALL_SEQUENCE),
        )

private const val UNINSTALL_CONDITION = """REMOVE~="ALL" AND NOT UPGRADINGPRODUCTCODE"""
private const val INSTALL_CONDITION = """NOT REMOVE~="ALL""""

/**
 * Set by `AppSearch` when a `shoesd` service exists before this install
 * touches anything: its `ImagePath` in the services key, 64-bit view.
 */
internal const val SHOESD_SERVICE_PROPERTY = "KVN_SHOESD_SERVICE"

/**
 * The rows that set [SHOESD_SERVICE_PROPERTY]. jpackage's MSI already has the
 * `AppSearch` and `RegLocator` tables and runs `AppSearch` (50) in both
 * sequences, ahead of every condition that reads the property.
 */
internal val msiSearchStatements: List<String> =
    listOf(
        "INSERT INTO `AppSearch` (`Property`, `Signature_`) VALUES ('$SHOESD_SERVICE_PROPERTY', 'KvnShoesdService')",
        // Root 2 is HKLM; type 2 a raw value, + 16 the 64-bit view.
        "INSERT INTO `RegLocator` (`Signature_`, `Root`, `Key`, `Name`, `Type`) " +
            "VALUES ('KvnShoesdService', 2, 'SYSTEM\\CurrentControlSet\\Services\\shoesd', 'ImagePath', 18)",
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
    val inserts =
        (msiSearchStatements.map { "Exec ${psLiteral(it)}" } + msiDaemonActions.map(::insertStatements))
            .joinToString("\n")
    val existing =
        psLiteral("SELECT `Action`, `Type` FROM `CustomAction` WHERE `Action` = '${msiDaemonActions.last().name}'")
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

/**
 * The two `Exec` lines that add [action]. Every statement is a single-quoted
 * PowerShell literal, so the SQL's own quotes -- and the conditions' double
 * quotes -- need no PowerShell escaping beyond [psLiteral]'s. The daemon's
 * `File` key, `$key` in the script, is the one value known only at run time.
 */
private fun insertStatements(action: MsiAction): String {
    val head =
        "INSERT INTO `CustomAction` (`Action`, `Type`, `Source`, `Target`) " +
            "VALUES ('${action.name}', ${action.type}, '"
    val tail = "', '${action.target}')"
    val customAction =
        if (action.source == DAEMON_FILE) {
            psLiteral(head) + " + ${'$'}key + " + psLiteral(tail)
        } else {
            psLiteral(head + action.source + tail)
        }
    val sequence =
        psLiteral(
            "INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) " +
                "VALUES ('${action.name}', '${action.condition}', ${action.sequence})",
        )
    return "Exec ($customAction)\nExec $sequence"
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
