package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

/**
 * Restores the daemon's execute bit inside a finished `.deb` or `.rpm`, and
 * gives the package's menu entry the `StartupWMClass` jpackage leaves out
 * ([withStartupWmClass]) — one round trip of the finished artifact for both,
 * since each needs one and the second is cheap once the first is open. The
 * same trip adds the maintainer-script lines that install, update and remove
 * the daemon ([LinuxDaemonScriptlets]), to a package that carries one.
 *
 * Since Compose 1.13 the packages are built from the app image, where the mode
 * is already right ([FixDaemonExecuteBitInAppImage]); it is set here again as
 * part of the same trip. The menu entry and the scripts exist only inside the
 * finished package, so for those the round trip is the only way in, and it
 * needs a real external-process call — [ExecOperations], constructor-injected
 * by Gradle rather than reached via `project.exec` or `providers.exec`, for the
 * same configuration-cache reason as the task type itself.
 */
abstract class FixDaemonExecuteBitInLinuxPackage
    @Inject
    constructor(
        private val execOperations: ExecOperations,
    ) : DefaultTask() {
        /**
         * `@Internal`, not `@InputDirectory`: this is a finalizer, and one runs
         * even when the task it finalizes *failed*. On a `packageRpm` that died
         * before writing its directory, an `@InputDirectory` fails validation
         * first and replaces jpackage's own error. `@Optional` does not help,
         * as it only permits an absent property value, and a value set from
         * `layout.buildDirectory.dir(...)` is always present.
         */
        @get:Internal
        abstract val packageDir: DirectoryProperty

        /** `deb` or `rpm`. */
        @get:Input
        abstract val format: Property<String>

        /** jpackage's install root, e.g. `/opt/kvn`; see `DesktopPackagingExtension.installRoot`. */
        @get:Input
        abstract val installRoot: Property<String>

        @get:Input
        abstract val daemonBinaryName: Property<String>

        /** See [checkDaemonNotRequired]. */
        @get:Input
        abstract val requireDaemon: Property<Boolean>

        /** The `packageName`; locates the menu entry ([installedDesktopEntryPath]). */
        @get:Input
        abstract val appName: Property<String>

        /** The windows' `WM_CLASS`, written to the menu entry ([awtWindowClass]). */
        @get:Input
        abstract val windowClass: Property<String>

        private fun output(vararg command: String): String {
            val out = ByteArrayOutputStream()
            execOperations.exec {
                commandLine(*command)
                standardOutput = out
            }
            return out.toString()
        }

        @TaskAction
        fun run() {
            // A finalizer runs even when the task it finalizes failed, and a
            // jpackage failure can leave no output directory at all. Returning
            // here keeps jpackage's own error the one the user reads.
            if (packageDir.orNull?.asFile?.isDirectory != true) return
            when (format.get()) {
                "deb" -> fixDeb()
                "rpm" -> fixRpm()
                else -> error("unknown format ${format.get()}")
            }
        }

        private fun artifact(extension: String): File? =
            packageDir
                .get()
                .asFile
                .listFiles { f -> f.extension == extension }
                ?.singleOrNull()

        // A straightforward, safe round trip through the same tool that
        // built the .deb — raw-extract (`-R`), fix the one file, rebuild
        // (`--build --root-owner-group`). No host tool beyond `dpkg-deb`,
        // already required to produce a .deb at all.
        private fun fixDeb() {
            val daemon = daemonBinaryName.get()
            val debFile = artifact("deb") ?: return
            if ("/$daemon" !in output("dpkg-deb", "-c", debFile.absolutePath)) {
                checkDaemonNotRequired(requireDaemon.get(), debFile.name, daemon)
            }

            val stagingDir = temporaryDir.resolve("shoesd-exec-fix-deb")
            stagingDir.deleteRecursively()
            execOperations.exec { commandLine("dpkg-deb", "-R", debFile.absolutePath, stagingDir.absolutePath) }
            val staged = stagingDir.resolve(installedDaemonPath(installRoot.get(), daemon).removePrefix("/"))
            if (staged.isFile) {
                check(staged.setExecutable(true, false)) { "could not make ${staged.absolutePath} executable" }
                addDebDaemonScriptlets(stagingDir.resolve("DEBIAN"))
            }
            val entryPath = installedDesktopEntryPath(installRoot.get(), appName.get())
            val entry = stagingDir.resolve(entryPath.removePrefix("/"))
            check(entry.isFile) { "${debFile.name} carries no menu entry at ${entry.absolutePath}" }
            entry.writeText(withStartupWmClass(entry.readText(), windowClass.get()))
            check(debFile.delete()) { "could not remove ${debFile.absolutePath} to rebuild it" }
            execOperations.exec {
                commandLine("dpkg-deb", "--build", "--root-owner-group", stagingDir.absolutePath, debFile.absolutePath)
            }
        }

        // Unlike a .deb, an .rpm bakes each file's mode into its own header,
        // not just the cpio payload underneath it — checked with
        // `rpm2cpio`/`cpio -tv` against a build made before this fix: the
        // payload entry already carried the wrong mode too, both sourced
        // from the same broken Compose copy, so patching just the payload
        // would not be enough, and hand-editing RPM's binary header is not a
        // safe "small fix". `rpmrebuild` is the standard tool for exactly
        // this: `-p` operates on a package file rather than an installed
        // one, `--change-files` (via `-m`) runs a command against a private
        // copy of the payload, and `--pug-from-fs` bakes the result's
        // permissions back into the rebuilt package (there is no rpmdb entry
        // for an uninstalled package to prefer instead). `_topdir` is
        // redirected under this task's own temp directory so the rebuild
        // does not scatter files under the build user's home directory.
        // Needs `rpmrebuild` on the build host, beyond the already-required
        // `rpmbuild` — `dnf install rpmrebuild` on Fedora.
        // jpackage's %preun unregisters the menu entry unconditionally, and
        // RPM runs the old package's %preun *after* the new package's %post
        // on an upgrade or a reinstall — so every update of KVN removed the
        // entry the new version had just registered (seen on a `dnf
        // reinstall` of this very package). The filter guards that one line
        // on `$1 = 0`, a real removal. Only packages built from now on carry
        // the guard, and it is the *old* package's %preun that runs, so the
        // first update from an unguarded 1.0.0 still loses the entry once.
        private fun fixRpm() {
            val daemon = daemonBinaryName.get()
            val rpmFile = artifact("rpm") ?: return
            val listing = output("rpm", "-qlp", rpmFile.absolutePath)
            val hasDaemon = "/$daemon" in listing
            if (!hasDaemon) checkDaemonNotRequired(requireDaemon.get(), rpmFile.name, daemon)
            val entry = installedDesktopEntryPath(installRoot.get(), appName.get())
            check(entry in listing.lines()) { "${rpmFile.name} carries no menu entry at $entry" }

            // Already through this task: a finalizer runs even when the
            // package task was up to date, and a second pass would add the
            // daemon's scriptlet lines twice.
            if (hasDaemon && LinuxDaemonScriptlets.MARKER in output("rpm", "-qp", "--scripts", rpmFile.absolutePath)) {
                return
            }

            val topDir = temporaryDir.resolve("shoesd-exec-fix-rpm")
            topDir.deleteRecursively()
            val installed = installedDaemonPath(installRoot.get(), daemon)
            // The same edit as withStartupWmClass, in sed because it runs
            // inside rpmrebuild's shell against its private copy of the payload.
            val wmClass = windowClass.get()
            val fixEntry =
                "sed -i -e '/^StartupWMClass=/d' -e '/^\\[Desktop Entry\\]/a StartupWMClass=$wmClass' " +
                    "\"${'$'}RPM_BUILD_ROOT$entry\""
            val changeFiles =
                if (hasDaemon) {
                    "chmod +x \"${'$'}RPM_BUILD_ROOT$installed\" && $fixEntry"
                } else {
                    fixEntry
                }
            val rebuildLog =
                output(
                    "rpmrebuild",
                    "-p",
                    "-n",
                    "--pug-from-fs",
                    "-D",
                    "_topdir ${topDir.absolutePath}",
                    "-m",
                    changeFiles,
                    "-f",
                    if (hasDaemon) rpmDaemonSpecFilter() else GUARD_PREUN_MENU_UNINSTALL,
                    rpmFile.absolutePath,
                )
            val rebuiltPath =
                rebuildLog
                    .lineSequence()
                    .firstOrNull { it.startsWith("result: ") }
                    ?.removePrefix("result: ")
                    ?.trim()
                    ?: error("rpmrebuild did not report a result path:\n$rebuildLog")
            if (hasDaemon) {
                val scripts = output("rpm", "-qp", "--scripts", rebuiltPath)
                val added = scripts.split(LinuxDaemonScriptlets.MARKER).size - 1
                check(added == RPM_DAEMON_SCRIPTLETS) {
                    "the rebuilt ${rpmFile.name} carries $added of the daemon's $RPM_DAEMON_SCRIPTLETS " +
                        "scriptlets:\n$scripts"
                }
            }
            check(rpmFile.delete()) { "could not remove ${rpmFile.absolutePath} to replace it" }
            File(rebuiltPath).copyTo(rpmFile)
        }

        /**
         * Adds [LinuxDaemonScriptlets.deb] to jpackage's maintainer scripts in
         * a `dpkg-deb -R` staging directory's `DEBIAN`. `writeText` keeps each
         * script's mode, which dpkg needs to be executable.
         */
        private fun addDebDaemonScriptlets(control: File) {
            val daemonPath = installedDaemonPath(installRoot.get(), daemonBinaryName.get())
            val additions = LinuxDaemonScriptlets.deb(daemonPath)
            for ((name, addition) in listOf(
                "preinst" to additions.preinst,
                "prerm" to additions.prerm,
                "postinst" to additions.postinst,
            )) {
                val script = control.resolve(name)
                check(script.isFile) { "jpackage's deb has no DEBIAN/$name to add the daemon's lines to" }
                script.writeText(LinuxDaemonScriptlets.intoDebScript(script.readText(), addition))
            }
        }

        /**
         * Writes [LinuxDaemonScriptlets.rpm] and the spec filter that reads it
         * in, and returns the command rpmrebuild runs as that filter. Files
         * rather than one long `-f` argument: rpmrebuild evaluates the filter
         * through a shell, and the scriptlets are full of quotes.
         */
        private fun rpmDaemonSpecFilter(): String {
            val dir = temporaryDir.resolve("daemon-scriptlets")
            dir.deleteRecursively()
            check(dir.mkdirs()) { "could not create ${dir.absolutePath}" }
            val scriptlets = LinuxDaemonScriptlets.rpm(installedDaemonPath(installRoot.get(), daemonBinaryName.get()))
            val pre = dir.resolve("pre.sh").apply { writeText(scriptlets.pre + "\n") }
            val preun = dir.resolve("preun.sh").apply { writeText(scriptlets.preun + "\n") }
            val posttrans = dir.resolve("posttrans.sh").apply { writeText(scriptlets.posttransSection) }
            val filter = dir.resolve("spec-filter.sh")
            filter.writeText(
                LinuxDaemonScriptlets.rpmSpecFilter(pre.absolutePath, preun.absolutePath, posttrans.absolutePath),
            )
            return "sh ${shQuote(filter.absolutePath)}"
        }
    }

/** `%pre`, `%preun` and `%posttrans`: see [LinuxDaemonScriptlets.rpm]. */
private const val RPM_DAEMON_SCRIPTLETS = 3

/**
 * The rpmrebuild spec filter for [FixDaemonExecuteBitInLinuxPackage]'s rpm
 * pass: `xdg-desktop-menu uninstall …` becomes `if [ "$1" = 0 ]; then …; fi`.
 * An `if`, not `[ … ] &&`, so the scriptlet still exits 0 on an upgrade —
 * RPM reports a failed %preun otherwise.
 */
internal const val GUARD_PREUN_MENU_UNINSTALL =
    "sed -e 's|^\\(xdg-desktop-menu uninstall .*\\)${'$'}|if [ \"${'$'}1\" = 0 ]; then \\1; fi|'"
