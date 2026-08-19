package com.github.kvn.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension

/**
 * Downloads prebuilt shoes native artifacts from GitHub releases.
 *
 * Apply this plugin to the **root** project. It registers:
 * - `downloadShoesAndroid` → androidApp/libs/shoes-release.aar
 * - `downloadShoesIos`     → iosApp/PacketTunnel/Shoes.xcframework
 * - `downloadShoesAll`     → both of the above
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

        val android =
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

        val ios =
            project.tasks.register("downloadShoesIos", DownloadShoesAssetTask::class.java) {
                group = "shoes"
                description = "Download Shoes.xcframework from GitHub releases → iosApp/PacketTunnel/"
                repo.set(ext.repo)
                version.set(ext.shoesVersion)
                assetName.set("Shoes.xcframework.zip")
                unpack.set(true)
                cacheDir.set(downloadCache)
                installDir.set(rootDir.resolve("iosApp/PacketTunnel"))
            }

        project.tasks.register("downloadShoesAll") {
            group = "shoes"
            description = "Download all shoes native artifacts (Android + iOS)"
            dependsOn(android, ios)
        }
    }
}
