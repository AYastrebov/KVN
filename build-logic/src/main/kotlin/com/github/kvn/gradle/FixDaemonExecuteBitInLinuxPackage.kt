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
 * Restores the daemon's execute bit inside a finished `.deb` or `.rpm`.
 *
 * `packageRpm` and `packageDeb` seal a finished archive in the same task action
 * that builds it, so by the time anything downstream runs, the wrong mode is
 * already inside the package — there is no leftover, inspectable app-image
 * directory for either (jpackage manages its own scratch directory and deletes
 * it), and fixing the distributable tasks does not reach them (see
 * [FixDaemonExecuteBitInAppImage] for the whole story of where the mode is
 * lost). The only remaining fix is to round-trip the *finished* artifact, which
 * needs a real external-process call — [ExecOperations], constructor-injected
 * by Gradle rather than reached via `project.exec` or `providers.exec`, for the
 * same configuration-cache reason as the task type itself.
 */
abstract class FixDaemonExecuteBitInLinuxPackage
    @Inject
    constructor(
        private val execOperations: ExecOperations,
    ) : DefaultTask() {
        /** `@Internal` for the same reason as [FixDaemonExecuteBitInAppImage.appDir]. */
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
                return
            }

            val stagingDir = temporaryDir.resolve("shoesd-exec-fix-deb")
            stagingDir.deleteRecursively()
            execOperations.exec { commandLine("dpkg-deb", "-R", debFile.absolutePath, stagingDir.absolutePath) }
            val staged = stagingDir.resolve(installedDaemonPath(installRoot.get(), daemon).removePrefix("/"))
            if (staged.isFile) {
                check(staged.setExecutable(true, false)) { "could not make ${staged.absolutePath} executable" }
            }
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
        private fun fixRpm() {
            val daemon = daemonBinaryName.get()
            val rpmFile = artifact("rpm") ?: return
            if ("/$daemon" !in output("rpm", "-qlp", rpmFile.absolutePath)) {
                checkDaemonNotRequired(requireDaemon.get(), rpmFile.name, daemon)
                return
            }

            val topDir = temporaryDir.resolve("shoesd-exec-fix-rpm")
            topDir.deleteRecursively()
            val installed = installedDaemonPath(installRoot.get(), daemon)
            val rebuildLog =
                output(
                    "rpmrebuild",
                    "-p",
                    "-n",
                    "--pug-from-fs",
                    "-D",
                    "_topdir ${topDir.absolutePath}",
                    "-m",
                    """chmod +x "${'$'}RPM_BUILD_ROOT$installed"""",
                    rpmFile.absolutePath,
                )
            val rebuiltPath =
                rebuildLog
                    .lineSequence()
                    .firstOrNull { it.startsWith("result: ") }
                    ?.removePrefix("result: ")
                    ?.trim()
                    ?: error("rpmrebuild did not report a result path:\n$rebuildLog")
            check(rpmFile.delete()) { "could not remove ${rpmFile.absolutePath} to replace it" }
            File(rebuiltPath).copyTo(rpmFile)
        }
    }
