package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject

/**
 * Adds loose files (the Gatekeeper readme, `uninstall.sh`) to the root of a
 * finished jpackage dmg.
 *
 * The dmg is rewritten, never the `KVN.app` inside it: the app image is signed
 * ad hoc by jpackage and one added byte inside the bundle would break that
 * signature. Only the volume around the app gains files.
 *
 * Runs as a finalizer, so it also runs after an up-to-date `packageDmg`, and
 * the dmg then already holds the files: copying over them is harmless, which is
 * what makes a second run idempotent. Like [FixDaemonExecuteBitInAppImage] it
 * returns quietly when the directory holds no `.dmg`.
 */
abstract class AddFilesToDmg
    @Inject
    constructor(
        private val execOperations: ExecOperations,
    ) : DefaultTask() {
        /** jpackage's `dmg/` output directory. */
        @get:Internal
        abstract val dmgDir: DirectoryProperty

        @get:InputFiles
        @get:PathSensitive(PathSensitivity.NAME_ONLY)
        abstract val extraFiles: ConfigurableFileCollection

        @TaskAction
        fun run() {
            val dmgs =
                dmgDir.orNull
                    ?.asFile
                    ?.listFiles { f -> f.extension == "dmg" }
                    .orEmpty()
            val files = extraFiles.files.toList()
            for (dmg in dmgs) {
                addFilesToDmg(dmg, files) { command ->
                    val out = ByteArrayOutputStream()
                    val result =
                        execOperations.exec {
                            commandLine(command)
                            standardOutput = out
                            errorOutput = out
                            isIgnoreExitValue = true
                        }
                    check(result.exitValue == 0) { "${command.joinToString(" ")} failed:\n$out" }
                }
                logger.lifecycle("${dmg.name}: added ${files.joinToString { it.name }}")
            }
        }
    }

private const val EXTRA_MB = 2L
private const val MB = 1024L * 1024L

/**
 * Rewrites [dmg] with [files] copied to the volume root under their own names.
 *
 * Steps: convert to a read-write image, grow it by [EXTRA_MB], attach it at a
 * private mount point, copy, detach (always), convert back to a compressed
 * image over the original. The read-write copy and the mount point live in a
 * temporary directory beside the dmg, removed afterwards even on failure.
 */
internal fun addFilesToDmg(
    dmg: File,
    files: List<File>,
    exec: (List<String>) -> Unit,
) {
    val work = Files.createTempDirectory(dmg.absoluteFile.parentFile.toPath(), ".dmgwork").toFile()
    try {
        val rw = File(work, "rw.dmg")
        val mount = File(work, "mnt").apply { mkdirs() }
        exec(listOf("hdiutil", "convert", dmg.path, "-format", "UDRW", "-o", rw.path))
        val megabytes = (rw.length() + EXTRA_MB * MB + MB - 1) / MB
        exec(listOf("hdiutil", "resize", "-size", "${megabytes}m", rw.path))
        exec(
            listOf(
                "hdiutil",
                "attach",
                rw.path,
                "-nobrowse",
                "-noverify",
                "-noautoopen",
                "-mountpoint",
                mount.path,
            ),
        )
        try {
            for (file in files) {
                Files.copy(
                    file.toPath(),
                    File(mount, file.name).toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.COPY_ATTRIBUTES,
                )
            }
        } finally {
            exec(listOf("hdiutil", "detach", mount.path))
        }
        exec(listOf("hdiutil", "convert", rw.path, "-format", "UDZO", "-ov", "-o", dmg.path))
    } finally {
        work.deleteRecursively()
    }
}

/** The dmg tasks [AddFilesToDmg] finalizes: macOS hosts only. */
internal fun dmgPackagingTargets(osName: String): List<DesktopPackagingTarget> =
    if (osName.startsWith("Mac")) {
        listOf(
            DesktopPackagingTarget("packageDmg", ComposeBuildType.DEBUG, format = "dmg"),
            DesktopPackagingTarget("packageReleaseDmg", ComposeBuildType.RELEASE, format = "dmg"),
        )
    } else {
        emptyList()
    }
