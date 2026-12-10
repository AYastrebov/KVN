package com.github.kvn.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.TaskProvider
import java.io.File

/**
 * Downloads prebuilt shoes native artifacts from GitHub releases.
 *
 * Apply this plugin to the **root** project. It registers
 * `downloadShoesAndroid` → androidApp/libs/shoes-release.aar, and, on macOS
 * and Linux hosts only, `downloadShoesDaemon` → the privileged `shoesd`
 * binary desktop drives over gRPC. Which host gets a daemon task at all is
 * decided by [daemonAssetName]; where one exists, [daemonResourceSubdir]
 * picks the `desktopApp/daemon/<subdir>` it is unpacked into — Compose's
 * `prepareAppResources` only syncs `common`, `<os>` and `<os>-<arch>`
 * subdirectories of `appResourcesRootDir`, never the root, so installing
 * straight into `desktopApp/daemon/` packages an app with an empty
 * `resources/`. The binary's execute bit is restored after unpacking
 * ([DownloadShoesAssetTask]'s `unpackInto`), since `File.copyTo` does not
 * carry it over.
 *
 * iOS is not downloaded here: the Xcode project depends on the `ShoesTunnel`
 * Swift package from the same repository, whose binary target pulls
 * `Shoes.xcframework.zip` from the release its `Package.swift` names. Keep
 * the package version pinned in `iosApp/iosApp.xcodeproj` equal to the
 * `shoes` entry in `gradle/libs.versions.toml` — the AAR and the XCFramework
 * must be the same release.
 *
 * The version comes from the `shoes` entry in `gradle/libs.versions.toml`.
 *
 * `-Pkvn.shoes.localDaemon=<path>` ([LOCAL_DAEMON_PROPERTY]) installs a locally
 * built `shoesd` in place of the release asset, for testing a shoes change
 * before it is released; the packaging checks then warn rather than fail on
 * its version.
 *
 * `kvn.shoes.build=true` ([BUILD_SHOES_PROPERTY]), as a Gradle property or a
 * line of `local.properties`, builds each of them from source instead
 * ([BuildShoesAssetTask]): the tag of the pinned release, or the checkout
 * `kvn.shoes.source` names. The download tasks keep their names and install
 * the build where they would have installed the download, so nothing that
 * depends on them changes; `buildShoesAndroid` and `buildShoesDaemon` run
 * only for the platform being built.
 *
 * Override the release source via the `shoesBinary` extension:
 * ```
 * shoesBinary {
 *     shoesVersion.set("0.3.0")
 *     repo.set("AYastrebov/shoes")
 * }
 * ```
 */
class ShoesBinaryPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val ext = project.extensions.create("shoesBinary", ShoesBinaryExtension::class.java)
        val rootDir = project.rootDir

        ext.shoesVersion.convention(catalogShoesVersion(project))

        // Cached outside the project tree so `clean` does not force a re-download.
        val downloadCache = project.gradle.gradleUserHomeDir.resolve("caches/kvn-shoes")

        val builtAndroid = registerBuild(project, ext, "buildShoesAndroid", "build-android.sh", "shoes-release.aar")
        project.tasks.register("downloadShoesAndroid", DownloadShoesAssetTask::class.java) {
            group = "shoes"
            description = "Download the shoes AAR from GitHub releases → androidApp/libs/"
            repo.set(ext.repo)
            version.set(ext.shoesVersion)
            assetName.set("shoes-release.aar")
            unpack.set(false)
            cacheDir.set(downloadCache)
            installDir.set(rootDir.resolve("androidApp/libs"))
            builtAndroid?.let { build -> builtAsset.set(build.flatMap { it.builtAsset }) }
        }

        // The daemon ships as its own asset rather than inside
        // shoes-<os>-<arch>.tar.gz: different feature set, different build,
        // and the CLI's consumers should not silently start receiving a root
        // daemon. Unpacked, unlike the AAR, because the tarball holds a bare
        // executable — see `payloadOf` in DownloadShoesAssetTask.
        //
        // Not registered at all where no asset exists, so `gradle tasks` on
        // Windows tells the truth rather than offering a task that 404s.
        val daemonAsset =
            daemonAssetName(
                osName = System.getProperty("os.name").orEmpty(),
                arch = System.getProperty("os.arch").orEmpty(),
            )
        if (daemonAsset != null) {
            // Compose's `prepareAppResources` only syncs `appResourcesRootDir`'s
            // `common`, `<os>` and `<os>-<arch>` subdirectories (verified against
            // compose-gradle-plugin 1.12.0's `configureCommonJvmDesktopTasks`); a
            // file sitting directly in the root, as `desktopApp/daemon/shoesd`
            // once did, is invisible to it and the packaged app ships with an
            // empty `resources/` — confirmed by `rpm -qlp` on a built RPM before
            // this fix. `daemonResourceSubdir` can't be null here: it agrees with
            // `daemonAssetName` on which OSes have a daemon at all.
            val subdir =
                requireNotNull(daemonResourceSubdir(System.getProperty("os.name").orEmpty())) {
                    "daemonAssetName found an asset but daemonResourceSubdir did not — they disagreed on the OS."
                }
            val builtDaemon = registerBuild(project, ext, "buildShoesDaemon", "build-desktop.sh", daemonAsset)
            project.tasks.register("downloadShoesDaemon", DownloadShoesAssetTask::class.java) {
                group = "shoes"
                description = "Download the shoesd daemon from GitHub releases → desktopApp/daemon/$subdir/"
                repo.set(ext.repo)
                version.set(ext.shoesVersion)
                assetName.set(daemonAsset)
                unpack.set(true)
                cacheDir.set(downloadCache)
                installDir.set(rootDir.resolve("desktopApp/daemon/$subdir"))
                localFile.fileProvider(
                    project.providers.gradleProperty(LOCAL_DAEMON_PROPERTY).map { path ->
                        File(path).takeIf { it.isAbsolute } ?: rootDir.resolve(path)
                    },
                )
                localFileName.set(daemonBinaryFileName(System.getProperty("os.name").orEmpty()))
                builtDaemon?.let { build -> builtAsset.set(build.flatMap { it.builtAsset }) }
            }
        }

        registerWintunDownload(project)
    }

    /**
     * The task that builds [asset] from source with [script], or null when
     * [BUILD_SHOES_PROPERTY] is off, which leaves the download as it was.
     */
    private fun registerBuild(
        project: Project,
        ext: ShoesBinaryExtension,
        name: String,
        script: String,
        asset: String,
    ): TaskProvider<BuildShoesAssetTask>? {
        if (!project.buildsShoesFromSource()) return null
        val source = project.shoesSourceDir()
        val lock =
            project.gradle.sharedServices.registerIfAbsent("shoesBuild", ShoesBuildLock::class.java) {
                maxParallelUsages.set(1)
            }
        return project.tasks.register(name, BuildShoesAssetTask::class.java) {
            usesService(lock)
            group = "shoes"
            description = "Build $asset from shoes's source"
            repo.set(ext.repo)
            version.set(ext.shoesVersion)
            sourceDir.fileProvider(source)
            // Resolved here, not in a provider: one would hold the project,
            // which the configuration cache cannot store.
            source.orNull?.let { dir ->
                sources.from(
                    project.fileTree(dir) {
                        include(SHOES_SOURCE_INCLUDES)
                        exclude(SHOES_SOURCE_EXCLUDES)
                    },
                )
            }
            cloneDir.set(project.gradle.gradleUserHomeDir.resolve("caches/kvn-shoes-source"))
            this.script.set(script)
            this.asset.set(asset)
            toolchain.set(project.kvnSetting(SHOES_TOOLCHAIN_PROPERTY))
            androidSdk.set(project.kvnSetting("sdk.dir"))
            gradlew.set(project.rootDir.resolve("gradlew"))
            builtAsset.set(project.layout.buildDirectory.file("shoes/$asset"))
        }
    }

    /**
     * shoes does not ship wintun.dll and `shoesd install` copies it from
     * beside `shoesd.exe`, so the Windows installer carries it. Registered on
     * every Windows host now, ahead of the shoesd asset: the zip exists and is
     * pinned, so unlike a missing release asset it cannot 404 a development
     * run. See [DownloadWintunTask].
     */
    private fun registerWintunDownload(project: Project) {
        val wintun =
            wintunArch(
                osName = System.getProperty("os.name").orEmpty(),
                arch = System.getProperty("os.arch").orEmpty(),
            ) ?: return
        val subdir = wintunResourceSubdir(wintun)
        project.tasks.register(WINTUN_DOWNLOAD_TASK, DownloadWintunTask::class.java) {
            group = "shoes"
            description = "Download WireGuard's signed wintun.dll → desktopApp/daemon/$subdir/"
            url.set(WINTUN_URL)
            sha256.set(WINTUN_SHA256)
            arch.set(wintun)
            cacheDir.set(project.gradle.gradleUserHomeDir.resolve("caches/kvn-wintun"))
            installDir.set(project.rootDir.resolve("desktopApp/daemon/$subdir"))
        }
    }
}

/**
 * The `shoes` entry in `gradle/libs.versions.toml`: the release every shoes
 * artifact is downloaded at, and the one the packaged daemon is checked
 * against ([daemonVersionProblem]).
 */
internal fun catalogShoesVersion(project: Project): String =
    project.extensions
        .getByType(VersionCatalogsExtension::class.java)
        .named("libs")
        .findVersion("shoes")
        .orElseThrow {
            IllegalStateException("Missing `shoes = \"<version>\"` in gradle/libs.versions.toml")
        }.requiredVersion

/** Registered on Windows hosts only; see [wintunArch]. */
internal const val WINTUN_DOWNLOAD_TASK = "downloadWintun"

/**
 * The official release, and the SHA-256 WireGuard's own build scripts pin for
 * it. Bump both together; the task refuses a zip that does not match.
 */
internal const val WINTUN_URL = "https://www.wintun.net/builds/wintun-0.14.1.zip"
internal const val WINTUN_SHA256 = "07c256185d6ee3652e09fa55c0b673e2624b565e02c4b9091c79ca7d2f24ef51"

/**
 * Which `shoesd` asset this build machine needs, or null where there is none.
 *
 * Resolved at configuration time from the *host*, because jpackage bundles a
 * runtime and a daemon for the machine it runs on — there is no
 * cross-packaging here, so the host is the target.
 *
 * Null rather than a default: an unknown architecture with a guessed asset
 * downloads a binary that cannot execute, and the failure surfaces at the
 * install prompt as a permissions error instead of at build time as a missing
 * release asset.
 *
 * Windows was null until shoes 0.5.2, which published the Windows daemon this
 * client was written against (`docs/shoes-agent-prompt-windows-daemon.md` is
 * the contract it answers). It is named here now, which is what stops a
 * Windows install falling back to `SimulatedEngine` — the fake VPN that
 * reports Connected and tunnels nothing. The asset must stay named only while
 * the pinned release actually carries it: `:desktopApp:run` depends on
 * `prepareAppResources`, which depends on the download, so a name with no
 * asset behind it 404s every development run on Windows rather than only
 * failing packaging.
 */
internal fun daemonAssetName(
    osName: String,
    arch: String,
): String? =
    when {
        osName.startsWith("Mac") && arch == "aarch64" -> "shoesd-macos-arm64.tar.gz"
        osName.startsWith("Linux") && arch == "aarch64" -> "shoesd-linux-arm64.tar.gz"
        osName.startsWith("Linux") && arch in setOf("amd64", "x86_64") -> "shoesd-linux-x86_64.tar.gz"
        osName.startsWith("Windows") && arch == "aarch64" -> "shoesd-windows-arm64.tar.gz"
        osName.startsWith("Windows") && arch in setOf("amd64", "x86_64") -> "shoesd-windows-x86_64.tar.gz"
        else -> null
    }

/**
 * Which subdirectory of `appResourcesRootDir` (`desktopApp/daemon`) the daemon
 * must be installed under for jpackage to actually bundle it.
 *
 * Compose's `prepareAppResources` task syncs only three subdirectories of
 * `appResourcesRootDir` — `common`, the current OS's id (`Os.getId()`, e.g.
 * `"linux"`), and the current target's id (`"<os>-<arch>"`) — never the root
 * itself. A bare file at the root is silently skipped: the Sync task reports
 * `NO-SOURCE` and the packaged app's `lib/app/resources/` ships empty. The
 * OS-only id is enough here (not `<os>-<arch>`) because there is no
 * cross-packaging — `daemonAssetName` already picked the one binary for this
 * host's architecture, so nothing else could land in this directory.
 */
internal fun daemonResourceSubdir(osName: String): String? =
    when {
        osName.startsWith("Mac") -> "macos"
        osName.startsWith("Linux") -> "linux"
        osName.startsWith("Windows") -> "windows"
        else -> null
    }
