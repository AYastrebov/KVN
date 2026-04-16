package com.github.kray.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Registers tasks for building native binaries used by KRay.
 *
 * Apply this plugin to the **root** project. It registers:
 * - `buildShoesAndroid`  → androidApp/libs/shoes-release.aar
 * - `buildShoesIos`      → iosApp/PacketTunnel/Shoes.xcframework
 * - `buildShoesDesktop`  → desktopApp/resources/xray + geo data  (xray-core subprocess)
 * - `buildShoesAll`      → all of the above
 *
 * Configure via the `shoesBinary` extension:
 * ```
 * shoesBinary {
 *     // Point to a local shoes checkout (skips cloning):
 *     shoesDir.set(file("../shoes"))
 *
 *     // Or let the plugin clone from GitHub:
 *     shoesVersion.set("main")
 *
 *     // Xray-core version for the desktop subprocess binary:
 *     xrayCoreVersion.set("main")
 * }
 * ```
 */
class ShoesBinaryPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val ext = project.extensions.create("shoesBinary", ShoesBinaryExtension::class.java)
        val rootDir = project.rootDir

        // shoes source — use local dir if configured, otherwise clone
        val defaultShoesSrcDir = rootDir.resolve(".shoes-src")

        val cloneShoes = project.tasks.register("cloneShoes", GitCloneTask::class.java) {
            group = "shoes"
            description = "Clone or update shoes source"
            repoUrl.set("https://github.com/cfal/shoes.git")
            gitRef.set(ext.shoesVersion)
            outputDir.set(defaultShoesSrcDir)
        }

        // Resolve the shoes source dir: explicit override takes priority over clone
        fun resolvedShoesDir() = if (ext.shoesDir.isPresent) {
            ext.shoesDir.get().asFile
        } else {
            defaultShoesSrcDir
        }

        // --- Android ---

        val buildAndroid = project.tasks.register("buildShoesAndroid", BuildShoesAndroidTask::class.java) {
            group = "shoes"
            description = "Build shoes AAR for Android → androidApp/libs/"
            shoesDir.fileValue(resolvedShoesDir())
            outputDir.set(rootDir.resolve("androidApp/libs"))
            if (!ext.shoesDir.isPresent) dependsOn(cloneShoes)
        }

        // --- iOS ---

        val buildIos = project.tasks.register("buildShoesIos", BuildShoesIosTask::class.java) {
            group = "shoes"
            description = "Build Shoes.xcframework for iOS → iosApp/PacketTunnel/"
            shoesDir.fileValue(resolvedShoesDir())
            outputDir.set(rootDir.resolve("iosApp/PacketTunnel"))
            if (!ext.shoesDir.isPresent) dependsOn(cloneShoes)
        }

        // --- Desktop (still xray-core subprocess) ---

        val xrayCoreSrcDir = rootDir.resolve(".xray-core-src")

        val cloneXrayCore = project.tasks.register("cloneXrayCore", GitCloneTask::class.java) {
            group = "shoes"
            description = "Clone or update Xray-core source (desktop subprocess)"
            repoUrl.set("https://github.com/XTLS/Xray-core.git")
            gitRef.set(ext.xrayCoreVersion)
            outputDir.set(xrayCoreSrcDir)
        }

        val buildDesktop = project.tasks.register("buildShoesDesktop", BuildXrayDesktopTask::class.java) {
            group = "shoes"
            description = "Build xray-core binary for Desktop → desktopApp/resources/"
            xrayCoreDir.set(xrayCoreSrcDir)
            outputDir.set(rootDir.resolve("desktopApp/resources"))
            dependsOn(cloneXrayCore)
        }

        // --- Aggregate ---

        project.tasks.register("buildShoesAll") {
            group = "shoes"
            description = "Build all native binaries (Android + iOS + Desktop)"
            dependsOn(buildAndroid, buildIos, buildDesktop)
        }
    }
}
