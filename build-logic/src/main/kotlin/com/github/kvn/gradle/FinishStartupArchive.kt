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
import java.nio.charset.Charset
import javax.inject.Inject

/**
 * Makes the startup archive Compose adds to the release app image fit to ship.
 *
 * Compose's `createReleaseAotArchive` starts the packaged app once and has the
 * JVM write the classes it loaded to `app.jsa`, beside the jars. Three things
 * are left to do, in this order:
 *
 *  1. The archive names every jar by its path on the build machine, home
 *     directory and all. [withoutBuildPath] overwrites that.
 *  2. A JVM that rejects its archive says nothing and starts slowly, so a
 *     broken one would ship unnoticed. The image's own `java` is asked to load
 *     the main class, and the build fails unless it comes out of the archive.
 *  3. On macOS jpackage sealed the bundle before the archive existed, and
 *     `codesign --verify --strict` then refuses it. It is sealed again, ad hoc
 *     as jpackage does it; a build signed with a real identity would have to
 *     pass that identity here.
 *
 * Runs between Compose's archive task and `createReleaseDistributable`, which
 * everything that reads the image depends on; see [DesktopPackagingPlugin].
 */
abstract class FinishStartupArchive
    @Inject
    constructor(
        private val execOperations: ExecOperations,
    ) : DefaultTask() {
        /**
         * The release app image. `@Internal`: the task rewrites it in place,
         * so it has no output of its own and is never up to date.
         */
        @get:Internal
        abstract val appDir: DirectoryProperty

        /** The directory whose path the archive must not carry: the root of this checkout. */
        @get:Internal
        abstract val buildRoot: DirectoryProperty

        /** The `packageName`, which is also the name of the launcher's `.cfg`. */
        @get:Input
        abstract val appName: Property<String>

        @get:Input
        abstract val osName: Property<String>

        @TaskAction
        fun run() {
            val image = appDir.get().asFile
            val layout = AppImageLayout(image, osName.get())
            val archive = layout.jars.resolve(STARTUP_ARCHIVE)
            check(
                archive.isFile,
            ) { "${image.name} has no $STARTUP_ARCHIVE: the training run wrote no startup archive." }

            val root = buildRoot.get().asFile
            val cleaned =
                withoutBuildPath(archive.readBytes(), setOf(root.absolutePath, root.canonicalPath), osName.get())
            // The JVM writes it read-only.
            check(archive.setWritable(true)) { "could not make $archive writable" }
            archive.writeBytes(cleaned)

            checkAccepted(layout, archive)
            if (osName.get().startsWith("Mac")) seal(image)
            logger.lifecycle(
                "${image.name}: startup archive of ${archive.length() / BYTES_PER_MB} MB, accepted by its JVM",
            )
        }

        private fun checkAccepted(
            layout: AppImageLayout,
            archive: File,
        ) {
            val launcher = LauncherConfig.parse(layout.jars.resolve("${appName.get()}.cfg").readLines(), layout.jars)
            // An argument file: the class path alone is longer than a Windows command line may be.
            val arguments = temporaryDir.resolve("accepted.args")
            arguments.writeText(
                archiveProbeArguments(archive, launcher).joinToString("\n", transform = ::quotedArgument),
            )
            val log = output(layout.java.path, "@$arguments")
            check(loadedFromArchive(log, launcher.mainClass)) {
                val reasons = log.lines().filter { "[warning]" in it || "[error" in it }.take(WARNINGS_SHOWN)
                "The JVM does not use ${archive.name}: ${launcher.mainClass} was loaded from its jar.\n" +
                    reasons.joinToString("\n")
            }
        }

        private fun seal(bundle: File) {
            val keep = "--preserve-metadata=identifier,entitlements,flags,runtime"
            output("codesign", "--force", "--sign", "-", keep, bundle.path)
            output("codesign", "--verify", "--deep", "--strict", bundle.path)
        }

        private fun output(vararg command: String): String {
            val out = ByteArrayOutputStream()
            val result =
                execOperations.exec {
                    commandLine(*command)
                    standardOutput = out
                    errorOutput = out
                    isIgnoreExitValue = true
                }
            check(result.exitValue == 0) { "${command.joinToString(" ")} failed:\n$out" }
            return out.toString()
        }
    }

/** The name Compose gives the archive in its `AppCdsPrebuild` mode. */
internal const val STARTUP_ARCHIVE = "app.jsa"

private const val BYTES_PER_MB = 1_000_000L
private const val WARNINGS_SHOWN = 5

/** Where jpackage puts the jars and the runtime inside [image] on each platform. */
internal class AppImageLayout(
    image: File,
    osName: String,
) {
    val jars: File = image.resolve(appImageJarsPath(osName))

    val java: File =
        image.resolve(
            when {
                osName.startsWith("Mac") -> "Contents/runtime/Contents/Home/bin/java"
                osName.startsWith("Windows") -> "runtime/bin/java.exe"
                else -> "lib/runtime/bin/java"
            },
        )
}

/** What the jpackage launcher starts, read off its `.cfg`. */
internal data class LauncherConfig(
    val mainClass: String,
    val classPath: List<String>,
) {
    companion object {
        fun parse(
            cfg: List<String>,
            jars: File,
        ): LauncherConfig {
            fun values(key: String) = cfg.filter { it.startsWith("$key=") }.map { it.substringAfter('=') }
            return LauncherConfig(
                mainClass = values("app.mainclass").single(),
                classPath = values("app.classpath").map { it.replace("\$APPDIR", jars.path) },
            )
        }
    }
}

/**
 * The options that make `java` load [launcher]'s main class and stop.
 *
 * `--dry-run`, because the answer needs a class to be loaded: measured on JBR
 * 21, `-version`, `-Xshare:on` and `-XX:+PrintSharedArchiveAndExit` read the
 * same for a good archive and for one the app then starts without.
 */
internal fun archiveProbeArguments(
    archive: File,
    launcher: LauncherConfig,
): List<String> =
    listOf(
        "-XX:SharedArchiveFile=${archive.path}",
        "-Xlog:class+load",
        "-cp",
        launcher.classPath.joinToString(File.pathSeparator),
        "--dry-run",
        launcher.mainClass,
    )

/** [argument] as one token of a `java` argument file, where a backslash escapes. */
internal fun quotedArgument(argument: String): String =
    "\"" + argument.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

/** Whether a `-Xlog:class+load` [log] shows [mainClass] coming from the app's archive, the "top" one of the two. */
internal fun loadedFromArchive(
    log: String,
    mainClass: String,
): Boolean = log.lineSequence().any { it.trimEnd().endsWith("$mainClass source: shared objects file (top)") }

/**
 * [archive] with every occurrence of the [buildPaths] overwritten by a path of
 * the same length that says nothing: `/Users/ann/KVN` becomes `/xxxxx/xxx/xxx`.
 *
 * The length has to stay, since the archive is a memory image. The path does
 * not: the JVM compares the jars by name below their common directory, which
 * is what lets an app be installed anywhere at all.
 *
 * Fails when the archive then holds no such neutral path, which means the JVM
 * wrote the real one in a form this did not recognise and it is still there.
 */
internal fun withoutBuildPath(
    archive: ByteArray,
    buildPaths: Set<String>,
    osName: String,
    charset: Charset = nativePathCharset(),
): ByteArray {
    val rule = PathRule(windows = osName.startsWith("Windows"))
    val cleaned = archive.copyOf()
    var neutralised = false
    for (path in buildPaths.map { rule.normal(it.toByteArray(charset)) }) {
        val neutral = rule.neutral(path)
        for (offset in 0..cleaned.size - path.size) {
            if (rule.matches(cleaned, offset, path)) {
                rule.neutral(cleaned.copyOfRange(offset, offset + path.size)).copyInto(cleaned, offset)
            }
            neutralised = neutralised || rule.matches(cleaned, offset, neutral)
        }
    }
    check(neutralised) {
        "The startup archive does not name its jars under ${buildPaths.joinToString(" or ")}, " +
            "so the path of this build may still be in it."
    }
    return cleaned
}

/** When two spellings are one path: on [windows], whatever the case and whichever the separator. */
private class PathRule(
    private val windows: Boolean,
) {
    private fun normal(byte: Byte): Byte =
        when {
            !windows -> byte
            byte == BACKSLASH -> SLASH
            byte in 'A'.code..'Z'.code -> (byte + ('a' - 'A')).toByte()
            else -> byte
        }

    fun normal(path: ByteArray): ByteArray = ByteArray(path.size) { normal(path[it]) }

    /** Whether [bytes] hold [normalPath] at [offset]. */
    fun matches(
        bytes: ByteArray,
        offset: Int,
        normalPath: ByteArray,
    ): Boolean = normalPath.indices.all { normal(bytes[offset + it]) == normalPath[it] }

    /** [path] as `x`, but for its separators and a drive, which must not become a different drive. */
    fun neutral(path: ByteArray): ByteArray {
        val drive = if (windows && path.getOrNull(1) == COLON) 2 else 0
        return ByteArray(path.size) { if (it < drive || normal(path[it]) == SLASH) path[it] else X }
    }

    private companion object {
        const val BACKSLASH = '\\'.code.toByte()
        const val SLASH = '/'.code.toByte()
        const val COLON = ':'.code.toByte()
        const val X = 'x'.code.toByte()
    }
}

/** The encoding the JVM keeps file names in, which on Windows is not UTF-8. */
private fun nativePathCharset(): Charset =
    System.getProperty("sun.jnu.encoding")?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
