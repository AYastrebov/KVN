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
 * What is wired up here, all documented in full where it happens:
 *  - the daemon's execute bit is repaired in each app image
 *    ([FixDaemonExecuteBitInAppImage]) and each finished Linux package
 *    ([FixDaemonExecuteBitInLinuxPackage]);
 *  - the release image's startup archive is cleaned, checked and sealed
 *    ([FinishStartupArchive]);
 *  - no app image is built before the staged resources are known to carry the
 *    pinned daemon ([VerifyStagedDaemon]);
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

        val osName = System.getProperty("os.name").orEmpty()
        ext.daemonBinaryName.convention(daemonBinaryFileName(osName))
        ext.expectedDaemonVersion.convention(catalogShoesVersion(project))
        ext.localDaemon.convention(project.bundlesLocalShoes())
        wire(project, ext, osName)
    }

    /** Everything [apply] attaches to Compose's tasks, apart from where the values in [ext] come from. */
    internal fun wire(
        project: Project,
        ext: DesktopPackagingExtension,
        osName: String,
    ) {
        // Whether a packaged artifact from *this* host must contain the daemon.
        val requireDaemon = daemonRequiredInPackages(osName)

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
            desktopPackagingTargets(osName).associate { target ->
                target.packagingTaskName to registerFix(project, ext, target, requireDaemon, osName)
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
        val (images, installers) = desktopPackagingTargets(osName).partition { it.format == null }
        val installerNames = installers.map { it.packagingTaskName }.toSet()
        project.tasks.matching { it.name in installerNames }.configureEach {
            finalizedBy(fixTasks.getValue(name))
        }

        wireAppImageSteps(project, images.associate { it.packagingTaskName to fixTasks.getValue(it.packagingTaskName) })
        wireStartupArchive(project, ext, osName)
        project.wireAppResourcesInput()
        wireStagedDaemonCheck(project, ext, osName, requireDaemon)
        wireDaemonDownload(project)
        wireMsiDaemonService(project, ext, osName)
        wireDmgExtraFiles(project, ext, osName)
    }

    /**
     * Finalizes each dmg task with [AddFilesToDmg], so the volume carries the
     * Gatekeeper readme and `uninstall.sh` beside `KVN.app`. Same shape as
     * [wireMsiDaemonService].
     */
    private fun wireDmgExtraFiles(
        project: Project,
        ext: DesktopPackagingExtension,
        osName: String,
    ) {
        val tasks =
            dmgPackagingTargets(osName).associate { target ->
                target.packagingTaskName to
                    project.tasks.register(target.dmgTaskName, AddFilesToDmg::class.java) {
                        description = "Add the readme and uninstall.sh to ${target.packagingTaskName}'s dmg"
                        dmgDir.set(project.layout.buildDirectory.dir(target.outputPath("", osName)))
                        extraFiles.from(ext.dmgExtraFiles)
                    }
            }
        project.tasks.matching { it.name in tasks }.configureEach {
            finalizedBy(tasks.getValue(name))
        }
    }

    /**
     * Finalizes each MSI task with [AddDaemonServiceToMsi], so the installer
     * installs, updates and removes the `shoesd` service. Same shape as the
     * execute-bit fixes above: registered up front against Compose's output
     * path, attached with `finalizedBy` from inside `configureEach`.
     */
    private fun wireMsiDaemonService(
        project: Project,
        ext: DesktopPackagingExtension,
        osName: String,
    ) {
        val tasks =
            msiPackagingTargets(osName).associate { target ->
                target.packagingTaskName to
                    project.tasks.register(target.msiTaskName, AddDaemonServiceToMsi::class.java) {
                        description =
                            "Make ${target.packagingTaskName}'s installer install and remove the daemon service"
                        msiDir.set(project.layout.buildDirectory.dir(target.outputPath("", osName)))
                        daemonBinaryName.set(ext.daemonBinaryName)
                    }
            }
        project.tasks.matching { it.name in tasks }.configureEach {
            finalizedBy(tasks.getValue(name))
        }
    }

    /**
     * Puts [VerifyStagedDaemon] between `prepareAppResources` and the tasks
     * that package the staging ([APP_IMAGE_JPACKAGE_TASKS]).
     *
     * The edge to `prepareAppResources` is by name: Compose registers it
     * lazily, and a string dependency is resolved when the graph is built
     * rather than now. The edges *from* the packaging tasks are `dependsOn` from
     * inside their own `configureEach`, the one kind of mutation the
     * container allows there (see the note on `finalizedBy` above).
     */
    private fun wireStagedDaemonCheck(
        project: Project,
        ext: DesktopPackagingExtension,
        osName: String,
        requireDaemon: Boolean,
    ) {
        val verify =
            project.tasks.register("verifyStagedDaemon", VerifyStagedDaemon::class.java) {
                description = "Fail the packaging build if the staged daemon is missing or not the pinned release"
                dependsOn(PREPARE_APP_RESOURCES)
                stagedDir.fileProvider(
                    project.provider {
                        project.tasks
                            .getByName(PREPARE_APP_RESOURCES)
                            .outputs.files.singleFile
                    },
                )
                daemonBinaryName.set(ext.daemonBinaryName)
                this.requireDaemon.set(requireDaemon)
                companions.set(stagedDaemonCompanions(osName))
                expectedDaemonVersion.set(ext.expectedDaemonVersion)
                localDaemon.set(ext.localDaemon)
            }
        project.tasks.matching { it.name in APP_IMAGE_JPACKAGE_TASKS.values }.configureEach {
            dependsOn(verify)
        }
    }

    private fun registerFix(
        project: Project,
        ext: DesktopPackagingExtension,
        target: DesktopPackagingTarget,
        requireDaemon: Boolean,
        osName: String,
    ): TaskProvider<out Task> {
        val outputDir =
            project.layout.buildDirectory.dir(
                ext.appName.map { target.outputPath(it, osName) },
            )
        return if (target.format == null) {
            project.tasks.register(target.fixTaskName, FixDaemonExecuteBitInAppImage::class.java) {
                description = "Restore the bundled daemon's execute bit in ${target.packagingTaskName}'s app image"
                dependsOn(APP_IMAGE_JPACKAGE_TASKS.getValue(target.packagingTaskName))
                appDir.set(outputDir)
                daemonBinaryName.set(ext.daemonBinaryName)
                this.osName.set(osName)
                this.requireDaemon.set(requireDaemon)
                expectedDaemonVersion.set(ext.expectedDaemonVersion)
                localDaemon.set(ext.localDaemon)
            }
        } else {
            project.tasks.register(target.fixTaskName, FixDaemonExecuteBitInLinuxPackage::class.java) {
                description =
                    "Restore the bundled daemon's execute bit and the menu entry's window class " +
                    "inside ${target.packagingTaskName}'s package"
                packageDir.set(outputDir)
                format.set(target.format)
                installRoot.set(ext.installRoot)
                daemonBinaryName.set(ext.daemonBinaryName)
                this.requireDaemon.set(requireDaemon)
                appName.set(ext.appName)
                windowClass.set(ext.mainClass.map(::awtWindowClass))
            }
        }
    }

    /**
     * Puts each app image's repair between the task that builds the image and
     * the task everything else waits for.
     *
     * Since Compose 1.13 those are two tasks: `createDistributableImpl` runs
     * jpackage, and `createDistributable` does nothing but depend on it. The
     * installers on every OS and the two `run*Distributable` tasks depend on
     * the second, so a step the second depends on is done before any of them
     * reads the image.
     *
     * That order matters because losing it is silent and *sticky*. `packageDmg`
     * copies whatever mode it finds, so an image read at 644 yields a dmg at
     * 644 — and Gradle's input fingerprint hashes content and paths, not POSIX
     * modes, so the later chmod does not invalidate anything: the next
     * `./gradlew packageDmg` reports `UP-TO-DATE` over a dmg that still carries
     * a daemon nobody can exec.
     *
     * The edge to the jpackage task is by name, resolved when the graph is
     * built, so a rename in a later Compose fails the build. It is also what
     * makes a failed jpackage the error the user reads: the repair then does
     * not run at all.
     */
    private fun wireAppImageSteps(
        project: Project,
        fixTasks: Map<String, TaskProvider<out Task>>,
    ) {
        project.tasks.matching { it.name in fixTasks }.configureEach {
            dependsOn(fixTasks.getValue(name))
        }
    }

    /**
     * Puts [FinishStartupArchive] between Compose's `createReleaseAotArchive`
     * and `createReleaseDistributable`, for the reasons on [wireAppImageSteps].
     *
     * By name again, and for the release image alone: it is the one build type
     * Compose lets a build script give an archive, so a release build without
     * one is a mistake in `desktopApp/build.gradle.kts` and fails here.
     */
    private fun wireStartupArchive(
        project: Project,
        ext: DesktopPackagingExtension,
        osName: String,
    ) {
        val release = desktopPackagingTargets(osName).single { it.packagingTaskName == RELEASE_APP_IMAGE_TASK }
        val finish =
            project.tasks.register("finishReleaseStartupArchive", FinishStartupArchive::class.java) {
                description =
                    "Remove the build path from the startup archive, check the JVM uses it, seal the app again"
                dependsOn("createReleaseAotArchive")
                mustRunAfter(release.fixTaskName)
                appDir.set(project.layout.buildDirectory.dir(ext.appName.map { release.outputPath(it, osName) }))
                buildRoot.set(project.rootProject.layout.projectDirectory)
                appName.set(ext.appName)
                this.osName.set(osName)
            }
        project.tasks.matching { it.name == RELEASE_APP_IMAGE_TASK }.configureEach {
            dependsOn(finish)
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
     * for the host (not yet on Windows), hence the guard; `tasks.names` does not
     * realize anything.
     *
     * `downloadWintun` rides the same edge on a Windows host: `wintun.dll` is
     * as much a part of a working Windows install as `shoesd.exe`, since
     * `shoesd install` copies it from beside the daemon and fails without it.
     */
    private fun wireDaemonDownload(project: Project) {
        val downloads =
            listOf(DAEMON_DOWNLOAD_TASK, WINTUN_DOWNLOAD_TASK)
                .filter { it in project.rootProject.tasks.names }
                .map { project.rootProject.tasks.named(it) }
        if (downloads.isEmpty()) return
        project.tasks.matching { it.name == "prepareAppResources" }.configureEach {
            dependsOn(downloads)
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
 * twin), and `deb`/`rpm`/`msi` for the installer tasks.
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
     * installers' own per-format directories — plus `.app` on macOS, where the
     * app image is a bundle rather than a plain directory. Getting that suffix
     * wrong is not a loud failure: [FixDaemonExecuteBitInAppImage] finds no
     * directory at the path and returns, and the build ships a daemon at mode
     * 644 having reported success. That is precisely what happened before this
     * parameter existed.
     */
    fun outputPath(
        appName: String,
        osName: String,
    ): String =
        when (format) {
            null -> "compose/binaries/${buildType.binariesDir}/app/$appName${appImageSuffix(osName)}"
            else -> "compose/binaries/${buildType.binariesDir}/$format"
        }

    /** `packageReleaseRpm` → `fixPackageReleaseRpmExecuteBit`. */
    val fixTaskName: String
        get() = "fix" + packagingTaskName.replaceFirstChar { it.uppercaseChar() } + "ExecuteBit"

    /** `packageReleaseMsi` → `addDaemonServiceToPackageReleaseMsi`. */
    val msiTaskName: String
        get() = "addDaemonServiceTo" + packagingTaskName.replaceFirstChar { it.uppercaseChar() }

    /** `packageReleaseDmg` → `addFilesToPackageReleaseDmg`. */
    val dmgTaskName: String
        get() = "addFilesTo" + packagingTaskName.replaceFirstChar { it.uppercaseChar() }
}

/**
 * Every packaging task on this host whose output needs the daemon's mode
 * corrected, because it stages `appResourcesRootDir` through the broken copy
 * described in [FixDaemonExecuteBitInAppImage].
 *
 * Both app-image tasks are here on every OS: the staging copy that drops the
 * execute bit is Compose's, not the platform's, so a `KVN.app` loses it exactly
 * as a Linux app image does.
 *
 * `packageReleaseDeb`/`packageReleaseRpm` are real tasks (`:desktopApp:tasks
 * --all`), writing to `main-release/{deb,rpm}`, and they stage the daemon
 * through the same broken copy as their debug counterparts. Leaving them
 * unwired is what would put a `shoesd` at mode 644 inside the *release*
 * installer — the exact artifact a user gets, and the exact failure this whole
 * plugin exists to prevent.
 *
 * The installer formats here are Linux's alone. All of them are built from the
 * app image, repaired by then, so what the Linux ones still need a round trip
 * for is the menu entry and the daemon's maintainer scripts, with the execute
 * bit set again on the way ([FixDaemonExecuteBitInLinuxPackage]). An MSI has
 * no execute bit, and a dmg holds the image as it is.
 */
internal fun desktopPackagingTargets(osName: String): List<DesktopPackagingTarget> =
    listOf(
        DesktopPackagingTarget("createDistributable", ComposeBuildType.DEBUG, format = null),
        DesktopPackagingTarget("createReleaseDistributable", ComposeBuildType.RELEASE, format = null),
    ) +
        if (osName.startsWith("Linux")) {
            listOf(
                DesktopPackagingTarget("packageDeb", ComposeBuildType.DEBUG, format = "deb"),
                DesktopPackagingTarget("packageRpm", ComposeBuildType.DEBUG, format = "rpm"),
                DesktopPackagingTarget("packageReleaseDeb", ComposeBuildType.RELEASE, format = "deb"),
                DesktopPackagingTarget("packageReleaseRpm", ComposeBuildType.RELEASE, format = "rpm"),
            )
        } else {
            emptyList()
        }

/**
 * The macOS app image is a bundle directory, `KVN.app`; everywhere else it is
 * a plain `KVN`.
 */
internal fun appImageSuffix(osName: String): String = if (osName.startsWith("Mac")) ".app" else ""

private const val RELEASE_APP_IMAGE_TASK = "createReleaseDistributable"

/**
 * The task that runs jpackage for each app image, by the name of the task that
 * stands for the finished one. The installers are built from the image, so
 * these two are the only tasks that read `prepareAppResources`' output.
 *
 * Until Compose 1.13 `createDistributable` ran jpackage itself. What was
 * attached to it here went on applying without error to the empty task of that
 * name, after the image was built: a new daemon alone left the image as it was.
 */
internal val APP_IMAGE_JPACKAGE_TASKS: Map<String, String> =
    mapOf(
        "createDistributable" to "createDistributableImpl",
        RELEASE_APP_IMAGE_TASK to "createReleaseDistributableImpl",
    )

/**
 * Whether an artifact packaged on this host must contain the daemon.
 *
 * Every host the app runs a daemon on: macOS, Linux and Windows. macOS was
 * excluded while [appImageDaemonPath] knew only the Linux layout — asserting
 * against a path that is wrong on macOS would have failed a correct build —
 * and the exclusion outlived the reason: it meant a macOS build with no daemon
 * shipped in silence, which is the failure this check exists to prevent.
 * Windows was excluded for as long as the app itself ran only the simulation
 * there. It does not any more — `selectEngine` drives a daemon on Windows —
 * so an MSI without one is the same fake VPN as a daemon-less `.deb`.
 *
 * Deliberately keyed on the OS and not on `daemonAssetName(osName, arch) !=
 * null`, which would read as the tighter rule and is the wrong one. There is
 * no Intel-macOS `shoesd` asset, and none for a Linux architecture outside
 * x86_64/arm64; keying on the asset would make [checkDaemonNotRequired] pass
 * on exactly those hosts, so packaging there would succeed and produce a
 * daemon-less app — a fake VPN that reports Connected and carries nothing.
 * Failing the packaging tasks is the intended outcome on such a host, and is
 * what already happened on an unsupported Linux architecture before macOS
 * joined the rule. `:desktopApp:run` is unaffected; it does not package.
 *
 * Windows is that case today on every architecture: shoes publishes no
 * Windows `shoesd` yet, so [daemonAssetName] has nothing to name and every
 * MSI build fails here until it does. That is the rule working.
 */
internal fun daemonRequiredInPackages(osName: String): Boolean =
    osName.startsWith("Linux") || osName.startsWith("Mac") || osName.startsWith("Windows")

/**
 * Where the daemon sits inside a Compose/jpackage app image.
 *
 * macOS wraps the whole layout in `Contents/`, so the two differ by more than
 * the bundle suffix [appImageSuffix] adds to the directory name. Windows has
 * no `lib/`: jpackage puts `app/` at the image root, beside `KVN.exe` and
 * `runtime/`. Measured against a built image on all three, not read off a
 * document.
 */
internal fun appImageDaemonPath(
    daemonBinaryName: String,
    osName: String,
): String = "${appImageJarsPath(osName)}/resources/$daemonBinaryName"

/** The directory of the app's jars and its launcher's `.cfg`; see [appImageDaemonPath] for the layouts. */
internal fun appImageJarsPath(osName: String): String =
    when {
        osName.startsWith("Mac") -> "Contents/app"
        osName.startsWith("Windows") -> "app"
        else -> "lib/app"
    }

/**
 * The daemon's file name on [osName]: `shoesd.exe` on Windows, where the
 * loader will not run a file without its extension, `shoesd` elsewhere. The
 * convention for [DesktopPackagingExtension.daemonBinaryName], and the name
 * the app's `DaemonPaths` looks for.
 */
internal fun daemonBinaryFileName(osName: String): String = if (osName.startsWith("Windows")) "shoesd.exe" else "shoesd"

/**
 * Compose's task that stages `appResourcesRootDir` — its one output directory
 * is the `--resource-dir` every jpackage task on the host is then handed.
 * [VerifyStagedDaemon] reads that directory off the task rather than off a
 * path copied from Compose's build layout: a copied path, read off a build
 * directory that held no resources at all, once named `compose/tmp/resources`
 * (the task stages into `compose/tmp/prepareAppResources`) and made every
 * MSI fail with "carries no shoesd.exe" over a staging that had it.
 */
internal const val PREPARE_APP_RESOURCES = "prepareAppResources"

/**
 * What must be staged beside the daemon for it to install: on Windows,
 * `wintun.dll` -- shoes does not ship it, and `shoesd install` copies it from
 * beside `shoesd.exe`. See `DownloadWintunTask`.
 */
internal fun stagedDaemonCompanions(osName: String): List<String> =
    if (osName.startsWith("Windows")) listOf("wintun.dll") else emptyList()

/**
 * Absolute path the daemon is installed to by a Linux package — the app image
 * layout rooted at jpackage's `--install-dir`.
 *
 * Linux by construction: `.deb` and `.rpm` are the only formats that install
 * an app image to a filesystem path, so this hard-codes the layout rather than
 * taking an OS it could only ever be given one value for.
 */
internal fun installedDaemonPath(
    installRoot: String,
    daemonBinaryName: String,
): String = installRoot.trimEnd('/') + "/" + appImageDaemonPath(daemonBinaryName, "Linux")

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
