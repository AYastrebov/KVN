package com.github.kvn.gradle

import org.gradle.api.logging.Logger
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The Gradle property that bundles a locally built `shoesd` instead of the
 * pinned release: `-Pkvn.shoes.localDaemon=/path/to/shoesd`.
 *
 * For testing a shoes change before it is released, which until now meant
 * installing a cargo build by hand with `sudo shoesd install`. Read by
 * [ShoesBinaryPlugin], which installs the file in place of the download, and
 * by [DesktopPackagingPlugin], whose version check then reports a mismatch
 * instead of failing on it — a local build is deliberately not the pinned
 * release.
 */
internal const val LOCAL_DAEMON_PROPERTY = "kvn.shoes.localDaemon"

/** `shoesd 0.8.2`, the first line `shoesd --version` prints. */
private val VERSION_LINE = Regex("""^shoesd\s+v?(\S+)""", RegexOption.MULTILINE)

/** The version `shoesd --version` reported in [output], or null when it reported none. */
internal fun reportedDaemonVersion(output: String): String? = VERSION_LINE.find(output)?.groupValues?.get(1)

/**
 * What is wrong with the daemon [where] names, given what its `--version`
 * printed, or null when it is the [expected] release.
 *
 * Exists because a shoes bump once left the previous daemon inside `KVN.app`
 * while the staging held the new one, and nothing in the build noticed: the
 * dmg would have shipped the defect the bump fixed. A version the build can
 * read off the binary it is about to ship is the cheapest check that cannot
 * be fooled by a stale copy anywhere upstream of it.
 */
internal fun daemonVersionProblem(
    where: String,
    output: String,
    expected: String,
): String? {
    val wanted = expected.removePrefix("v")
    val reported = reportedDaemonVersion(output)
    return when (reported) {
        wanted -> null
        null -> {
            val printed = output.trim().ifEmpty { "nothing" }
            "$where did not report a version; `shoesd --version` printed: $printed"
        }
        else ->
            "$where is shoesd $reported, but gradle/libs.versions.toml pins shoes $wanted. " +
                "Run :downloadShoesDaemon, or bundle a local build on purpose with " +
                "-P$LOCAL_DAEMON_PROPERTY=<path>."
    }
}

/**
 * Runs [binary] with `--version` and applies [daemonVersionProblem]: fails
 * the build on a mismatch, or only warns when [localDaemon] says the
 * mismatch is deliberate.
 *
 * Runnable here because there is no cross-packaging: the daemon bundled on a
 * host is that host's.
 */
internal fun ExecOperations.checkDaemonVersion(
    logger: Logger,
    where: String,
    binary: File,
    expected: String,
    localDaemon: Boolean,
) {
    val output = ByteArrayOutputStream()
    exec {
        commandLine(binary.absolutePath, "--version")
        standardOutput = output
        errorOutput = output
        isIgnoreExitValue = true
    }
    val problem = daemonVersionProblem(where, output.toString(), expected) ?: return
    if (localDaemon) {
        logger.warn("$problem (a local daemon was requested, so this is not an error)")
    } else {
        error(problem)
    }
}
