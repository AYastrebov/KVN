package com.github.kvn.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension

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

        val catalogVersion =
            project.extensions
                .getByType(VersionCatalogsExtension::class.java)
                .named("libs")
                .findVersion("shoes")
                .orElseThrow {
                    IllegalStateException("Missing `shoes = \"<version>\"` in gradle/libs.versions.toml")
                }.requiredVersion
        ext.shoesVersion.convention(catalogVersion)

        // Cached outside the project tree so `clean` does not force a re-download.
        val downloadCache = project.gradle.gradleUserHomeDir.resolve("caches/kvn-shoes")

        project.tasks.register("downloadShoesAndroid", DownloadShoesAssetTask::class.java) {
            group = "shoes"
            description = "Download the shoes AAR from GitHub releases → androidApp/libs/"
            repo.set(ext.repo)
            version.set(ext.shoesVersion)
            assetName.set("shoes-release.aar")
            unpack.set(false)
            cacheDir.set(downloadCache)
            installDir.set(rootDir.resolve("androidApp/libs"))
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
            project.tasks.register("downloadShoesDaemon", DownloadShoesAssetTask::class.java) {
                group = "shoes"
                description = "Download the shoesd daemon from GitHub releases → desktopApp/daemon/$subdir/"
                repo.set(ext.repo)
                version.set(ext.shoesVersion)
                assetName.set(daemonAsset)
                unpack.set(true)
                cacheDir.set(downloadCache)
                installDir.set(rootDir.resolve("desktopApp/daemon/$subdir"))
            }
        }
    }
}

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
 */
internal fun daemonAssetName(
    osName: String,
    arch: String,
): String? =
    when {
        osName.startsWith("Mac") && arch == "aarch64" -> "shoesd-macos-arm64.tar.gz"
        osName.startsWith("Linux") && arch == "aarch64" -> "shoesd-linux-arm64.tar.gz"
        osName.startsWith("Linux") && arch in setOf("amd64", "x86_64") -> "shoesd-linux-x86_64.tar.gz"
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
        else -> null
    }
