package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction

/**
 * Refuses to start an installer build whose staged resources carry no daemon.
 *
 * The Linux installers are checked after the fact, inside the finished
 * `.deb`/`.rpm` ([FixDaemonExecuteBitInLinuxPackage]), because they had to be
 * unpacked anyway to repair the daemon's execute bit. An MSI has no execute
 * bit to repair and is a database rather than an archive, so there is nothing
 * to gain from opening it — and checking what jpackage is *about* to be given
 * fails before it spends a minute building the wrong thing.
 *
 * What is checked is `prepareAppResources`' output ([STAGED_APP_RESOURCES]),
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
     * `build/compose/tmp/prepareAppResources`. `@Internal` for the reason
     * given on [FixDaemonExecuteBitInAppImage.appDir].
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

    @TaskAction
    fun run() {
        val staged = stagedDir.get().asFile
        if (!staged.resolve(daemonBinaryName.get()).isFile) {
            checkDaemonNotRequired(requireDaemon.get(), "The staged resource directory", daemonBinaryName.get())
            return
        }
        val missing = companions.get().filterNot { staged.resolve(it).isFile }
        check(missing.isEmpty()) {
            "The staged resource directory has ${daemonBinaryName.get()} but not ${missing.joinToString()}, " +
                "without which it cannot install. Run :downloadWintun."
        }
    }
}
