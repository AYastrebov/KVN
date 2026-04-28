package com.github.kvn.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Registers tasks for building shoes native binaries for all platforms.
 *
 * Apply this plugin to the **root** project. It registers:
 * - `buildShoesAndroid`  → androidApp/libs/shoes-release.aar
 * - `buildShoesIos`      → iosApp/PacketTunnel/Shoes.xcframework
 * - `buildShoesAll`      → all of the above
 *
 * Desktop is currently disabled (not a priority). Re-enable by uncommenting
 * the Desktop section below and adding buildDesktop to buildShoesAll.
 *
 * Configure via the `shoesBinary` extension:
 * ```
 * shoesBinary {
 *     // Point to a local shoes checkout (skips cloning):
 *     shoesDir.set(file("../shoes"))
 *
 *     // Or let the plugin clone from GitHub:
 *     shoesVersion.set("main")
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
            description = "Clone or update shoes source (KVN fork with Reality fixes)"
            repoUrl.set("https://github.com/AYastrebov/shoes.git")
            gitRef.set(ext.shoesVersion)
            outputDir.set(defaultShoesSrcDir)
        }

        // Lazy provider — evaluated only when a task actually runs, not during
        // configuration. This avoids reading ext.shoesDir before build.gradle.kts
        // has finished setting it.
        val resolvedShoesDir = ext.shoesDir.orElse(
            project.layout.projectDirectory.dir(defaultShoesSrcDir.relativeTo(rootDir).path)
        )

        // --- Android ---

        // Read AGP version from the version catalog so the injected settings.gradle.kts
        // always matches the KVN project — no hardcoded version constant needed.
        val agpVersion = project.extensions
            .getByType(org.gradle.api.artifacts.VersionCatalogsExtension::class.java)
            .named("libs")
            .findVersion("agp")
            .map { it.requiredVersion }
            .orElse("8.13.2") // fallback if catalog not available

        val buildAndroid = project.tasks.register("buildShoesAndroid", BuildShoesAndroidTask::class.java) {
            group = "shoes"
            description = "Build shoes AAR for Android → androidApp/libs/"
            shoesDir.set(resolvedShoesDir)
            gradlewPath.set(project.rootProject.file("gradlew").absolutePath)
            this.agpVersion.set(agpVersion)
            outputDir.set(rootDir.resolve("androidApp/libs"))
            if (!ext.shoesDir.isPresent) dependsOn(cloneShoes)
        }

        // --- iOS ---

        val buildIos = project.tasks.register("buildShoesIos", BuildShoesIosTask::class.java) {
            group = "shoes"
            description = "Build Shoes.xcframework for iOS → iosApp/PacketTunnel/"
            shoesDir.set(resolvedShoesDir)
            outputDir.set(rootDir.resolve("iosApp/PacketTunnel"))
            if (!ext.shoesDir.isPresent) dependsOn(cloneShoes)
        }

        // --- Desktop (disabled — not a priority right now) ---
        //
        // val buildDesktop = project.tasks.register("buildShoesDesktop", BuildShoesDesktopTask::class.java) {
        //     group = "shoes"
        //     description = "Build shoes binary for Desktop → desktopApp/resources/"
        //     shoesDir.set(resolvedShoesDir)
        //     outputDir.set(rootDir.resolve("desktopApp/resources"))
        //     if (!ext.shoesDir.isPresent) dependsOn(cloneShoes)
        // }

        // --- Aggregate ---

        project.tasks.register("buildShoesAll") {
            group = "shoes"
            description = "Build all shoes native binaries (Android + iOS)"
            dependsOn(buildAndroid, buildIos)
        }
    }
}
