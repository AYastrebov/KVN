package com.github.kvn.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension

/**
 * Downloads prebuilt shoes native artifacts from GitHub releases.
 *
 * Apply this plugin to the **root** project. It registers
 * `downloadShoesAndroid` → androidApp/libs/shoes-release.aar.
 *
 * iOS is not downloaded here: the Xcode project depends on the `ShoesTunnel`
 * Swift package from the same repository, whose binary target pulls
 * `Shoes.xcframework.zip` from the release its `Package.swift` names. Keep
 * the package version pinned in `iosApp/iosApp.xcodeproj` equal to the
 * `shoes` entry in `gradle/libs.versions.toml` — the AAR and the XCFramework
 * must be the same release.
 *
 * The version comes from the `shoes` entry in `gradle/libs.versions.toml`.
 * Desktop is not wired up — `:desktopApp` is not in the build right now.
 * Release assets for it exist (`shoes-<os>-<arch>.tar.gz`) when it comes back.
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
            project.tasks.register("downloadShoesDaemon", DownloadShoesAssetTask::class.java) {
                group = "shoes"
                description = "Download the shoesd daemon from GitHub releases → desktopApp/daemon/"
                repo.set(ext.repo)
                version.set(ext.shoesVersion)
                assetName.set(daemonAsset)
                unpack.set(true)
                cacheDir.set(downloadCache)
                installDir.set(rootDir.resolve("desktopApp/daemon"))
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
