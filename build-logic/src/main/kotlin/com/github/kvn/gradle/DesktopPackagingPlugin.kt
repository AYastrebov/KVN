package com.github.kvn.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider

/**
 * Makes the desktop packaging tasks produce an artifact whose bundled `shoesd`
 * is actually executable, and makes them wait for the daemon download.
 *
 * Apply to `desktopApp`, after the Compose Desktop plugin:
 * ```
 * plugins {
 *     alias(libs.plugins.compose.multiplatform)
 *     id("com.github.kvn.desktop-packaging")
 * }
 * ```
 *
 * Two things are wired up here, both documented in full where they happen:
 *  - every Compose packaging task gets a finalizer that repairs the daemon's
 *    execute bit in its finished output ([FixDaemonExecuteBitInAppImage],
 *    [FixDaemonExecuteBitInLinuxPackage]);
 *  - `prepareAppResources` is made to depend on the root project's
 *    `downloadShoesDaemon`, so a clean checkout cannot package a daemon-less
 *    app.
 *
 * Tune the three literals it needs through the `desktopPackaging` extension
 * ([DesktopPackagingExtension]); `appName` in particular must be kept equal to
 * `nativeDistributions.packageName`.
 */
class DesktopPackagingPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val ext = project.extensions.create("desktopPackaging", DesktopPackagingExtension::class.java)

        // Whether a packaged artifact from *this* host must contain the daemon.
        val requireDaemon = daemonRequiredInPackages(System.getProperty("os.name").orEmpty())

        // Registered unconditionally, up front, with their input directories
        // pointed at Compose's own well-known output layout (`main` /
        // `main-release` under `compose/binaries`) rather than read off the
        // live jpackage task object. Two things were tried and measured to
        // fail first: reading `destinationDir`/`packageName` off the jpackage
        // task from *inside* its own `tasks.named(...)` configuration block,
        // and doing the same from a `configureEach` over the packaging tasks —
        // both `TaskContainer.register` and even
        // `NamedDomainObjectProvider.configure` on a *different*,
        // already-registered task throw "cannot be executed in the current
        // context" from inside another task's own realization, which locks the
        // whole container, not just the task being realized. Computing the
        // path here sidesteps that entirely, at the cost of `appName` having to
        // match `nativeDistributions.packageName` by hand.
        val fixTasks: Map<String, TaskProvider<out Task>> =
            desktopPackagingTargets().associate { target ->
                target.packagingTaskName to registerFix(project, ext, target, requireDaemon)
            }

        // `finalizedBy` only, never `.configure {}` on the fix-up
        // `TaskProvider`s — declaring that edge is a mutation of *this* task
        // (the one being realized), not of the other one, which is what the
        // container allows from inside `configureEach`. `configureEach`
        // tolerates the packaging tasks not existing yet at apply time, unlike
        // `tasks.named(...)`, because Compose registers them lazily, once
        // `nativeDistributions {}` has been fully read.
        //
        // Matched by name rather than `withType<AbstractJPackageTask>()`: the
        // block switches on the name anyway, so the type filter selected
        // nothing the name test does not, and it would have put the Compose
        // Gradle plugin on this build-logic module's compile classpath for no
        // behavioural gain. Verified with `--dry-run` that the finalizers are
        // still in the graph for `packageRpm` and `packageReleaseRpm`.
        project.tasks.matching { it.name in fixTasks }.configureEach {
            finalizedBy(fixTasks.getValue(name))
        }

        wireDaemonDownload(project)
    }

    private fun registerFix(
        project: Project,
        ext: DesktopPackagingExtension,
        target: DesktopPackagingTarget,
        requireDaemon: Boolean,
    ): TaskProvider<out Task> {
        val outputDir =
            project.layout.buildDirectory.dir(
                ext.appName.map { target.outputPath(it) },
            )
        return if (target.format == null) {
            project.tasks.register(target.fixTaskName, FixDaemonExecuteBitInAppImage::class.java) {
                description = "Restore the bundled daemon's execute bit in ${target.packagingTaskName}'s app image"
                appDir.set(outputDir)
                daemonBinaryName.set(ext.daemonBinaryName)
                this.requireDaemon.set(requireDaemon)
            }
        } else {
            project.tasks.register(target.fixTaskName, FixDaemonExecuteBitInLinuxPackage::class.java) {
                description = "Restore the bundled daemon's execute bit inside ${target.packagingTaskName}'s package"
                packageDir.set(outputDir)
                format.set(target.format)
                installRoot.set(ext.installRoot)
                daemonBinaryName.set(ext.daemonBinaryName)
                this.requireDaemon.set(requireDaemon)
            }
        }
    }

    /**
     * Nothing else made packaging wait for the daemon download, so a clean
     * checkout could run `packageRpm` to completion with an empty
     * `desktopApp/daemon/`: `prepareAppResources` reports NO-SOURCE, the fix
     * tasks find no `shoesd` in the finished package, and the installer ships
     * without a daemon. `androidApp` has had the equivalent edge since the AAR
     * moved to a download (`preBuild.dependsOn(downloadShoesAndroid)`); this is
     * desktop's.
     *
     * `prepareAppResources` is the single choke point — one task, shared by the
     * debug and release app-image and by every `package*` task (verified in
     * `:desktopApp:tasks --all`: there is no `prepareReleaseAppResources`) — so
     * one edge covers all six artifacts. `tasks.matching {}` rather than
     * `tasks.named(...)` because Compose registers it lazily.
     * `downloadShoesDaemon` is only registered where a `shoesd` asset exists
     * for the host (never on Windows), hence the guard; `tasks.names` does not
     * realize anything.
     */
    private fun wireDaemonDownload(project: Project) {
        val shoesDaemonDownload =
            DAEMON_DOWNLOAD_TASK
                .takeIf { it in project.rootProject.tasks.names }
                ?.let { project.rootProject.tasks.named(it) }
                ?: return
        project.tasks.matching { it.name == "prepareAppResources" }.configureEach {
            dependsOn(shoesDaemonDownload)
        }
    }

    private companion object {
        const val DAEMON_DOWNLOAD_TASK = "downloadShoesDaemon"
    }
}

/** Which `compose/binaries` subdirectory a build type's artifacts land in. */
internal enum class ComposeBuildType(
    val binariesDir: String,
) {
    DEBUG("main"),
    RELEASE("main-release"),
}

/**
 * One Compose packaging task whose output needs the daemon's mode corrected.
 *
 * [format] is null for the raw app image (`createDistributable` and its release
 * twin), and `deb`/`rpm` for the installer tasks.
 */
internal data class DesktopPackagingTarget(
    val packagingTaskName: String,
    val buildType: ComposeBuildType,
    val format: String?,
) {
    /**
     * Where Compose writes this task's output, relative to the build directory.
     *
     * The app image is a directory named after the package, one level below the
     * installers' own per-format directories.
     */
    fun outputPath(appName: String): String =
        when (format) {
            null -> "compose/binaries/${buildType.binariesDir}/app/$appName"
            else -> "compose/binaries/${buildType.binariesDir}/$format"
        }

    /** `packageReleaseRpm` → `fixPackageReleaseRpmExecuteBit`. */
    val fixTaskName: String
        get() = "fix" + packagingTaskName.replaceFirstChar { it.uppercaseChar() } + "ExecuteBit"
}

/**
 * Every packaging task that stages `appResourcesRootDir` through the broken
 * copy described in [FixDaemonExecuteBitInAppImage].
 *
 * `packageReleaseDeb`/`packageReleaseRpm` are real tasks (`:desktopApp:tasks
 * --all`), writing to `main-release/{deb,rpm}`, and they stage the daemon
 * through the same broken copy as their debug counterparts. Leaving them
 * unwired is what would put a `shoesd` at mode 644 inside the *release*
 * installer — the exact artifact a user gets, and the exact failure this whole
 * plugin exists to prevent.
 *
 * Msi and Dmg are absent on purpose: see [daemonRequiredInPackages] — macOS
 * lays its app image out differently and Windows has no daemon at all.
 */
internal fun desktopPackagingTargets(): List<DesktopPackagingTarget> =
    listOf(
        DesktopPackagingTarget("createDistributable", ComposeBuildType.DEBUG, format = null),
        DesktopPackagingTarget("createReleaseDistributable", ComposeBuildType.RELEASE, format = null),
        DesktopPackagingTarget("packageDeb", ComposeBuildType.DEBUG, format = "deb"),
        DesktopPackagingTarget("packageRpm", ComposeBuildType.DEBUG, format = "rpm"),
        DesktopPackagingTarget("packageReleaseDeb", ComposeBuildType.RELEASE, format = "deb"),
        DesktopPackagingTarget("packageReleaseRpm", ComposeBuildType.RELEASE, format = "rpm"),
    )

/**
 * Whether an artifact packaged on this host must contain the daemon.
 *
 * Linux only, deliberately: macOS's app image is
 * `KVN.app/Contents/app/resources`, not the `lib/app/resources` the fix tasks
 * read, so asserting there would fail a correct build. The Linux
 * `.deb`/`.rpm`/app-image layout is the one this whole plugin was written
 * against and measured on. Windows has no `shoesd` asset at all.
 */
internal fun daemonRequiredInPackages(osName: String): Boolean = osName.startsWith("Linux")

/** Where the daemon sits inside a Compose/jpackage app image. */
internal fun appImageDaemonPath(daemonBinaryName: String): String = "lib/app/resources/$daemonBinaryName"

/**
 * Absolute path the daemon is installed to by a Linux package — the app image
 * layout rooted at jpackage's `--install-dir`.
 */
internal fun installedDaemonPath(
    installRoot: String,
    daemonBinaryName: String,
): String = installRoot.trimEnd('/') + "/" + appImageDaemonPath(daemonBinaryName)

/**
 * Refuses to produce a daemon-less artifact, loudly, rather than letting one
 * ship. Without a bundled `shoesd` the installed app finds no daemon, offers no
 * install, and quietly runs `SimulatedEngine` — a fake VPN that reports
 * Connected and tunnels nothing, with no way for a user to tell.
 *
 * Ordinarily unreachable now that `prepareAppResources` depends on
 * `downloadShoesDaemon`; it still fires on a Linux host whose architecture has
 * no `shoesd` release asset, where [ShoesBinaryPlugin] registers no download
 * task at all and there is therefore nothing to depend on.
 */
internal fun checkDaemonNotRequired(
    requireDaemon: Boolean,
    artifact: String,
    daemonBinaryName: String,
) {
    check(!requireDaemon) {
        "$artifact carries no $daemonBinaryName. A KVN built without the daemon silently falls back to " +
            "the simulated engine, which reports a connection and tunnels nothing. Run " +
            ":downloadShoesDaemon — if no such task exists, this host's architecture has no " +
            "$daemonBinaryName release asset (see daemonAssetName in build-logic)."
    }
}
