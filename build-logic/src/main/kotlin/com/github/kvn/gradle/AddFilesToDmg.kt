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
                addFilesToDmg(dmg, files, exec = { command ->
                    val out = ByteArrayOutputStream()
                    val result =
                        execOperations.exec {
                            commandLine(command)
                            standardOutput = out
                            errorOutput = out
                            isIgnoreExitValue = true
                        }
                    check(result.exitValue == 0) { "${command.joinToString(" ")} failed:\n$out" }
                })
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
 * private mount point, copy, detach (always), convert to a compressed image
 * inside the work directory and move that over the original atomically, so the
 * only copy of the dmg is never half-written. The work directory is beside the
 * dmg (same filesystem) and is removed afterwards, except when the volume could
 * not be detached: deleting through a live mount would reach into the volume,
 * so the directory is left and named in the error.
 */
internal fun addFilesToDmg(
    dmg: File,
    files: List<File>,
    pause: (Long) -> Unit = { Thread.sleep(it) },
    exec: (List<String>) -> Unit,
) {
    val work = Files.createTempDirectory(dmg.absoluteFile.parentFile.toPath(), ".dmgwork").toFile()
    var mountLive = false
    try {
        val rw = File(work, "rw.dmg")
        val out = File(work, "out.dmg")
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
        mountLive = true
        val copied =
            runCatching {
                for (file in files) {
                    Files.copy(
                        file.toPath(),
                        File(mount, file.name).toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.COPY_ATTRIBUTES,
                    )
                }
            }
        val detachFailure = detach(mount, pause, exec)
        if (detachFailure == null) mountLive = false
        copied.exceptionOrNull()?.let { primary ->
            // The copy's own failure is the one to read; a detach failure rides along.
            if (detachFailure != null) primary.addSuppressed(detachFailure)
            throw primary
        }
        check(detachFailure == null) { "Could not detach ${mount.path}; left $work in place" }
        exec(listOf("hdiutil", "convert", rw.path, "-format", "UDZO", "-o", out.path))
        Files.move(out.toPath(), dmg.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        if (!mountLive) work.deleteRecursively()
    }
}

private const val DETACH_ATTEMPTS = 3
private const val DETACH_PAUSE_MS = 1000L

/** Detaches [mount], retrying a busy volume, then forcing. Returns the failure, or null. */
private fun detach(
    mount: File,
    pause: (Long) -> Unit,
    exec: (List<String>) -> Unit,
): Throwable? {
    var last: Throwable? = null
    for (attempt in 0 until DETACH_ATTEMPTS) {
        val result = runCatching { exec(listOf("hdiutil", "detach", mount.path)) }
        if (result.isSuccess) return null
        last = result.exceptionOrNull()
        if (attempt < DETACH_ATTEMPTS - 1) pause(DETACH_PAUSE_MS)
    }
    val forced = runCatching { exec(listOf("hdiutil", "detach", "-force", mount.path)) }
    return forced.exceptionOrNull()?.also { last?.let(it::addSuppressed) }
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
