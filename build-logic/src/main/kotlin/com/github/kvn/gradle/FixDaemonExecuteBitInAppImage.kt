package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

/**
 * Restores the daemon's execute bit inside a finished Compose app image, and
 * checks that the daemon there is the pinned release ([daemonVersionProblem]).
 *
 * jpackage's own file copy preserves POSIX permissions — decompiling the JDK
 * 17 jpackage module shows `jdk.jpackage.internal.IOUtils.copyFile` uses
 * `Files.copy` with `COPY_ATTRIBUTES` — so it is not the culprit. The execute
 * bit is lost one step earlier, inside the Compose Gradle plugin's own
 * `AbstractJPackageTask.prepareWorkingDir()`: it stages `appResourcesRootDir`
 * into a private `--input` tree with a plain `kotlin.io.FilesKt.copyTo`, which
 * carries no file attribute, and that staging happens inside the same opaque
 * task action that then invokes jpackage — there is no Gradle-level
 * `doFirst`/`doLast` seam between the two to correct it mid-flight. A root
 * daemon shipped at `644` cannot be exec'd by `pkexec`, or by anyone (`shoesd
 * install` never even starts), so it is fixed on each packaging task's own
 * *finished* output instead, the last point still reachable from the build.
 *
 * A real task type, not a `doLast {}` closure glued onto Compose's task: a
 * `doLast` lambda written directly in a build script captures the script's own
 * instance the moment it references anything not already a property of the task
 * it is attached to — `providers`, `project`, even a same-file top-level
 * `fun`/`val` — because those names only resolve through the script's implicit
 * receiver. The configuration cache then refuses to serialize the task, since
 * that receiver behaves like a `Project` (measured by reading its own problems
 * report through two failed attempts, not guessed). A proper task subclass has
 * no such receiver: its only captured state is its own declared
 * inputs/outputs and `@Inject`ed services, which is exactly what the
 * configuration cache knows how to serialize.
 *
 * `createDistributable`/`createReleaseDistributable` produce a directory that
 * survives after the task runs, so a plain chmod on it is enough. They are
 * fixed for their own sake (`runDistributable` and anyone shipping the raw
 * app-image), but — verified with `--dry-run` — neither `packageRpm` nor
 * `packageDeb` depends on or consumes this output; each invokes jpackage itself
 * from `createRuntimeImage` + `prepareAppResources` directly, doing its own
 * private copy of the same broken shape. Fixing the distributable tasks alone
 * does not fix the installers, hence [FixDaemonExecuteBitInLinuxPackage].
 *
 * macOS is the exception, and the reason it needs no package-level twin:
 * `packageDmg` *does* consume `createDistributable`'s app image, so this task
 * is the whole fix there — provided it has run first, which is what
 * `DesktopPackagingPlugin`'s `wireAppImageConsumers` makes certain. The same
 * wiring covers `runDistributable`, on every platform: it launches the app
 * image, and `shoesd install` is what execs the daemon inside it.
 */
abstract class FixDaemonExecuteBitInAppImage : DefaultTask() {
    /**
     * The finished app image, e.g. `build/compose/binaries/main/app/KVN`.
     *
     * `@Internal`, not `@InputDirectory`. These tasks are finalizers, and a
     * finalizer runs even when the task it finalizes *failed* — so on a
     * `createDistributable` that died before writing its output directory, an
     * `@InputDirectory` here fails validation first and replaces the real
     * jpackage error with "specifies directory ... which doesn't exist".
     * `@Optional` does not help: measured on Gradle 9.6.1, it only permits an
     * *absent* property value, and a value set from
     * `layout.buildDirectory.dir(...)` is always present — the directory behind
     * it simply may not exist yet. `@Internal` plus an explicit existence check
     * in the action is what actually keeps the underlying failure visible.
     * Nothing is lost: a task that rewrites its own input in place and declares
     * no outputs is never up to date anyway.
     */
    @get:Internal
    abstract val appDir: DirectoryProperty

    @get:Input
    abstract val daemonBinaryName: Property<String>

    /**
     * The build host's `os.name`, resolved at configuration time rather than
     * read from `System` in the action: it decides the layout inside the image
     * ([appImageDaemonPath]), and a task input that changes with the host is
     * one the up-to-date check has to see.
     */
    @get:Input
    abstract val osName: Property<String>

    /** See [checkDaemonNotRequired] for why an absent daemon can be fatal. */
    @get:Input
    abstract val requireDaemon: Property<Boolean>

    /** The pinned `shoes` release the image must carry; see [daemonVersionProblem]. */
    @get:Input
    abstract val expectedDaemonVersion: Property<String>

    /** Whether a local daemon was bundled on purpose ([LOCAL_DAEMON_PROPERTY]). */
    @get:Input
    abstract val localDaemon: Property<Boolean>

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun run() {
        // A finalizer runs even when the task it finalizes failed, which can
        // leave no app image at all. Returning keeps jpackage's own error the
        // one the user reads.
        val dir = appDir.orNull?.asFile?.takeIf { it.isDirectory } ?: return
        val daemon = dir.resolve(appImageDaemonPath(daemonBinaryName.get(), osName.get()))
        if (daemon.isFile) {
            check(daemon.setExecutable(true, false)) { "could not make ${daemon.absolutePath} executable" }
            // The image, not the staging: a stale image beside a fresh staging
            // is exactly what this caught being shipped.
            execOperations.checkDaemonVersion(
                logger,
                "The daemon in ${dir.name}",
                daemon,
                expectedDaemonVersion.get(),
                localDaemon.get(),
            )
        } else {
            checkDaemonNotRequired(requireDaemon.get(), dir.name, daemonBinaryName.get())
        }
    }
}
