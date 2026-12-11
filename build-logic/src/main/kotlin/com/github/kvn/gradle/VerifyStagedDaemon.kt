package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

/**
 * Refuses to build an app image from staged resources that carry no daemon,
 * or a daemon that is not the pinned release ([daemonVersionProblem]).
 *
 * Runs ahead of jpackage ([APP_IMAGE_JPACKAGE_TASKS]) on every host, before it
 * spends a minute on the wrong binary. The image is checked again afterwards
 * ([FixDaemonExecuteBitInAppImage]), since a stale image beside a correct
 * staging is the failure that made this check exist. For an MSI these two are
 * all there is: it is a database rather than an archive, not worth opening.
 *
 * What is checked is `prepareAppResources`' output ([PREPARE_APP_RESOURCES]),
 * not `desktopApp/daemon/`: the staging copy is what jpackage reads, and a
 * daemon in the source tree under a subdirectory Compose does not sync (see
 * `daemonResourceSubdir`) would pass a source-tree check and still ship
 * nothing.
 *
 * Never up to date: it declares no outputs, which is right for a check that
 * must look at the staged tree every time it is asked.
 */
abstract class VerifyStagedDaemon : DefaultTask() {
    /**
     * `prepareAppResources`' output directory, read off the task. `@Internal`,
     * as the task is never up to date anyway.
     */
    @get:Internal
    abstract val stagedDir: DirectoryProperty

    @get:Input
    abstract val daemonBinaryName: Property<String>

    /** See [checkDaemonNotRequired]. */
    @get:Input
    abstract val requireDaemon: Property<Boolean>

    /**
     * Files the daemon cannot install without, checked once the daemon itself
     * is there: on Windows, `wintun.dll`, which `shoesd install` copies from
     * beside `shoesd.exe` and fails without. See [stagedDaemonCompanions].
     */
    @get:Input
    abstract val companions: ListProperty<String>

    /** The pinned `shoes` release; see [daemonVersionProblem]. */
    @get:Input
    abstract val expectedDaemonVersion: Property<String>

    /** Whether a local daemon was bundled on purpose ([LOCAL_DAEMON_PROPERTY]). */
    @get:Input
    abstract val localDaemon: Property<Boolean>

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun run() {
        val staged = stagedDir.get().asFile
        checkStagedDaemon(staged, daemonBinaryName.get(), requireDaemon.get(), companions.get())
        val daemon = staged.resolve(daemonBinaryName.get())
        if (daemon.isFile) {
            execOperations.checkDaemonVersion(
                logger,
                "The staged daemon",
                daemon,
                expectedDaemonVersion.get(),
                localDaemon.get(),
            )
        }
    }
}

/**
 * [VerifyStagedDaemon]'s check, apart from the task so it can be tested.
 *
 * A [staged] directory that does not exist is its own failure, not "carries
 * no daemon": that message, over a directory nothing had ever staged into,
 * is what kept a wrong staging path hidden while the daemon sat in the
 * source tree. `prepareAppResources` creates nothing when it has nothing to
 * stage, so without [requireDaemon] a missing directory is simply no daemon.
 */
internal fun checkStagedDaemon(
    staged: File,
    daemonBinaryName: String,
    requireDaemon: Boolean,
    companions: List<String>,
) {
    check(staged.isDirectory || !requireDaemon) {
        "The staged resource directory $staged does not exist: either prepareAppResources had nothing " +
            "to stage (run :downloadShoesDaemon) or this is not where it stages."
    }
    if (!staged.resolve(daemonBinaryName).isFile) {
        checkDaemonNotRequired(requireDaemon, "The staged resource directory", daemonBinaryName)
        return
    }
    val missing = companions.filterNot { staged.resolve(it).isFile }
    check(missing.isEmpty()) {
        "The staged resource directory has $daemonBinaryName but not ${missing.joinToString()}, " +
            "without which it cannot install. Run :downloadWintun."
    }
}
