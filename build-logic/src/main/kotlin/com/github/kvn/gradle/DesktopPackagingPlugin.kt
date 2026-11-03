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
 * Three things are wired up here, all documented in full where they happen:
 *  - every Compose packaging task gets a finalizer that repairs the daemon's
 *    execute bit in its finished output ([FixDaemonExecuteBitInAppImage],
 *    [FixDaemonExecuteBitInLinuxPackage]);
 *  - on Windows, the MSI tasks first check that the staged resources carry
 *    the daemon at all ([VerifyStagedDaemon]);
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
        ext.localDaemon.convention(
            project.providers
                .gradleProperty(LOCAL_DAEMON_PROPERTY)
                .map { true }
                .orElse(false),
        )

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
        project.tasks.matching { it.name in fixTasks }.configureEach {
            finalizedBy(fixTasks.getValue(name))
        }

        wireAppImageConsumers(project, fixTasks, osName)
        project.wireAppResourcesInput(osName)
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
     * Puts [VerifyStagedDaemon] between `prepareAppResources` and every task
     * that packages the staging ([appResourcesReaders]): the app images, and
     * the installers built straight from the staging — Linux's packages and
     * Windows' MSIs, which cannot reasonably be opened afterwards.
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
        val checked = appResourcesReaders(osName)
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
        project.tasks.matching { it.name in checked }.configureEach {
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
     * Makes everything that *consumes* an app image wait for that image to be
     * repaired.
     *
     * `finalizedBy` alone is not enough, and the gap is not theoretical. A
     * finalizer is guaranteed to run after the task it finalizes, not before
     * everything else that reads that task's output; under `--parallel` a
     * consumer is free to start the moment `createDistributable` finishes.
     *
     * Losing that race is both silent and *sticky*, which is what makes it
     * worth an explicit edge rather than a comment. Measured on this build:
     * `packageDmg` faithfully copies whatever mode it finds, so an image read
     * at 644 yields a dmg at 644 — and Gradle's input fingerprint hashes
     * content and paths, not POSIX modes, so the later chmod does not
     * invalidate anything. The next `./gradlew packageDmg` then reports
     * `UP-TO-DATE` over a dmg that still carries a daemon nobody can exec.
     * Only a clean build regenerates it. A build directory created before this
     * wiring existed is in exactly that state and will not repair itself; run
     * `clean` once.
     *
     * The consumers are the two `run*Distributable` tasks on every OS — the
     * app image is what they launch — and, on macOS only, the two dmg tasks.
     * Linux's `packageDeb`/`packageRpm` are absent on purpose: they do not
     * consume this output at all, but run jpackage themselves and stage their
     * own copy, which is why they have repair tasks of their own.
     *
     * Declared as `dependsOn` from the consumer, which is a mutation of the
     * task being configured — the only kind `configureEach` permits here; see
     * the note on `finalizedBy` above. No cycle: the fix task depends on
     * nothing.
     */
    private fun wireAppImageConsumers(
        project: Project,
        fixTasks: Map<String, TaskProvider<out Task>>,
        osName: String,
    ) {
        val consumers = appImageConsumers(osName)
        project.tasks.matching { it.name in consumers }.configureEach {
            dependsOn(fixTasks.getValue(consumers.getValue(name)))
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
 * The installer formats here are Linux's alone, and the other two stay out for
 * different reasons. Msi has a daemon but no execute bit to repair — Windows
 * has no such bit — so its only check is that one is there at all, made before
 * jpackage runs by [VerifyStagedDaemon]. Dmg needs no task of its own: unlike
 * `packageDeb`/`packageRpm`, which run jpackage themselves from
 * `createRuntimeImage` + `prepareAppResources`, `packageDmg` *consumes*
 * `createDistributable`'s finished app image (confirmed with `--dry-run`), so
 * repairing that image before the dmg is built repairs the dmg. Making that
 * ordering a real edge rather than a hope is `wireAppImageConsumers`' job, via
 * [appImageConsumers].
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

/**
 * Tasks that read a finished app image, mapped to the app-image task that
 * produced it — see [DesktopPackagingPlugin]'s `wireAppImageConsumers` for why
 * each must wait for that image's repair rather than trusting a finalizer.
 */
internal fun appImageConsumers(osName: String): Map<String, String> =
    mapOf(
        "runDistributable" to "createDistributable",
        "runReleaseDistributable" to "createReleaseDistributable",
    ) +
        if (osName.startsWith("Mac")) {
            mapOf(
                "packageDmg" to "createDistributable",
                "packageReleaseDmg" to "createReleaseDistributable",
            )
        } else {
            emptyMap()
        }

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
): String =
    when {
        osName.startsWith("Mac") -> "Contents/app/resources/$daemonBinaryName"
        osName.startsWith("Windows") -> "app/resources/$daemonBinaryName"
        else -> "lib/app/resources/$daemonBinaryName"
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
 * The installer tasks that run jpackage straight from the staged resources
 * and whose output cannot reasonably be opened afterwards to look for the
 * daemon — an MSI is a database, not an archive — so the check runs on what
 * they are about to be given instead. See [VerifyStagedDaemon].
 */
internal fun stagedDaemonCheckedBy(osName: String): Set<String> =
    if (osName.startsWith("Windows")) setOf("packageMsi", "packageReleaseMsi") else emptySet()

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
