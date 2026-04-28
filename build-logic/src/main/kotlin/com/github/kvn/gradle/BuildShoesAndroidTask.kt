package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

/**
 * Builds the shoes Android AAR by delegating to `scripts/build-android.sh`
 * from the shoes repository. Requires Rust + rustup, Android NDK, Java 17+.
 * cargo-ndk is installed automatically if missing.
 */
abstract class BuildShoesAndroidTask : DefaultTask() {

    @get:Inject
    abstract val execOps: ExecOperations

    /**
     * Root of the shoes repository. Marked @Internal so Gradle does NOT hash
     * the entire tree (which includes target/ with hundreds of MB of Rust
     * build artifacts). Actual up-to-date tracking uses [sourceFiles].
     */
    @get:Internal
    abstract val shoesDir: DirectoryProperty

    /**
     * Narrow file set for up-to-date checks — only Rust sources, Cargo
     * manifests, and build scripts. Avoids hashing the massive target/ dir.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val sourceFiles: FileCollection
        get() = shoesDir.asFileTree.matching {
            include("**/*.rs", "**/Cargo.toml", "**/Cargo.lock", "scripts/**")
            exclude("target/**", "output/**")
        }

    /** Absolute path to the project's gradlew — set during configuration by the plugin. */
    @get:Input
    abstract val gradlewPath: Property<String>

    /** AGP version to inject into shoes/android — read from the version catalog by the plugin. */
    @get:Input
    abstract val agpVersion: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val srcDir = shoesDir.get().asFile
        val outDir = outputDir.get().asFile
        outDir.mkdirs()

        val script = srcDir.resolve("scripts/build-android.sh")
        check(script.exists()) { "build-android.sh not found at ${script.absolutePath}" }

        // shoes/android hardcodes AGP 8.3.2 + Kotlin 1.9.22, which requires Gradle 8.x.
        // Instead of hunting for a cached Gradle 8.x, inject a settings.gradle.kts that
        // overrides plugin versions via resolutionStrategy so our Gradle 9.x works.
        injectSettingsOverride(srcDir.resolve("android"), agpVersion.get())

        // Create a `gradle` shim that delegates to the KVN project's gradlew.
        val shimDir = temporaryDir
        shimDir.mkdirs()
        val shimFile = shimDir.resolve("gradle")
        shimFile.writeText("#!/bin/sh\nexec \"${gradlewPath.get()}\" \"\$@\"\n")
        shimFile.setExecutable(true)

        val augmentedPath = "${shimDir.absolutePath}:${RustToolchain.augmentedPath}"
        logger.lifecycle("cargo: ${RustToolchain.cargo}")

        execOps.exec {
            commandLine("bash", script.absolutePath)
            workingDir(srcDir)
            environment("PATH", augmentedPath)
            environment("ANDROID_HOME", resolveAndroidHome())
        }

        // Script outputs to shoes/output/android/shoes-release.aar
        val aar = srcDir.resolve("output/android/shoes-release.aar")
        check(aar.exists()) { "AAR not found at ${aar.absolutePath}" }
        val dest = outDir.resolve("shoes-release.aar")
        if (!dest.exists() || aar.lastModified() > dest.lastModified()) {
            aar.copyTo(dest, overwrite = true)
            logger.lifecycle("Android AAR → ${dest.absolutePath}")
        } else {
            logger.lifecycle("Android AAR unchanged, skipping copy.")
        }
    }

    /**
     * Injects a settings.gradle.kts into shoes/android/ that overrides AGP and
     * Kotlin plugin versions via resolutionStrategy. This lets us use our Gradle 9.x
     * with shoes' AGP 8.3.2 build file — no need to modify shoes source or find
     * a cached Gradle 8.x.
     */
    /**
     * Injects a settings.gradle.kts into shoes/android/ that overrides the AGP
     * version via resolutionStrategy. This lets our Gradle 9.x work with shoes'
     * build file without modifying shoes source. Kotlin version is left as-is
     * (shoes uses 1.9.22 which is compatible with Gradle 9.x).
     */
    private fun injectSettingsOverride(androidDir: File, agp: String) {
        androidDir.resolve("settings.gradle.kts").writeText(
            """
            |pluginManagement {
            |    repositories {
            |        google()
            |        mavenCentral()
            |        gradlePluginPortal()
            |    }
            |    resolutionStrategy {
            |        eachPlugin {
            |            if (requested.id.id.startsWith("com.android")) {
            |                useVersion("$agp")
            |            }
            |        }
            |    }
            |}
            |dependencyResolutionManagement {
            |    repositories {
            |        google()
            |        mavenCentral()
            |    }
            |}
            |""".trimMargin()
        )
        logger.lifecycle("Injected settings.gradle.kts → AGP $agp")
    }

    private fun resolveAndroidHome(): String {
        System.getenv("ANDROID_HOME")?.let { return it }
        File(System.getProperty("user.home"), "Library/Android/sdk").takeIf { it.exists() }?.let { return it.absolutePath }
        File(System.getProperty("user.home"), "Android/sdk").takeIf { it.exists() }?.let { return it.absolutePath }
        error("ANDROID_HOME is not set and could not be auto-detected.")
    }
}
