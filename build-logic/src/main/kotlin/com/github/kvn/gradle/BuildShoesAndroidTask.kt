package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileCollection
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

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val srcDir = shoesDir.get().asFile
        val outDir = outputDir.get().asFile
        outDir.mkdirs()

        val script = srcDir.resolve("scripts/build-android.sh")
        check(script.exists()) { "build-android.sh not found at ${script.absolutePath}" }

        // The upstream build-android.sh requires `gradle` on PATH but ships no gradlew.
        // Create a temporary shim named `gradle` that delegates to a compatible Gradle 8.x binary.
        // (AGP 8.3.2 used by shoes/android requires Gradle 8.4-8.7; Gradle 9.x is incompatible.)
        val gradleBin = resolveGradle8Bin()
        // Use task's temporaryDir — Gradle manages its lifecycle, no leak.
        val shimDir = temporaryDir
        shimDir.mkdirs()
        val shimFile = shimDir.resolve("gradle")
        shimFile.writeText("#!/bin/sh\nexec \"${gradleBin.absolutePath}\" \"\$@\"\n")
        shimFile.setExecutable(true)
        logger.lifecycle("gradle shim → ${gradleBin.absolutePath}")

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
     * Finds a Gradle 8.x binary from the local wrapper cache.
     * AGP 8.3.2 (used in shoes/android) requires Gradle 8.4-8.7.
     * Path pattern: ~/.gradle/wrapper/dists/gradle-8.x-{type}/{hash}/gradle-8.x/bin/gradle
     */
    private fun resolveGradle8Bin(): File {
        val gradleUserHome = System.getenv("GRADLE_USER_HOME")
            ?: "${System.getProperty("user.home")}/.gradle"
        val distsDir = File(gradleUserHome, "wrapper/dists")
        if (distsDir.exists()) {
            val gradle8Bin = distsDir.listFiles()
                ?.filter { it.name.matches(Regex("gradle-8\\..*")) }
                ?.sortedByDescending { it.name }  // prefer highest 8.x
                ?.firstNotNullOfOrNull { distDir ->
                    // distDir = gradle-8.6-bin/{hash}/gradle-8.6/bin/gradle
                    distDir.listFiles()?.firstNotNullOfOrNull { hashDir ->
                        hashDir.listFiles()?.firstNotNullOfOrNull { versionDir ->
                            val bin = File(versionDir, "bin/gradle")
                            bin.takeIf { it.canExecute() }
                        }
                    }
                }
            if (gradle8Bin != null) return gradle8Bin
        }
        error(
            "No compatible Gradle 8.x installation found in $gradleUserHome/wrapper/dists.\n" +
            "shoes/android requires Gradle 8.4-8.7 (AGP 8.3.2 constraint).\n" +
            "Install via: sdk install gradle 8.6"
        )
    }

    private fun resolveAndroidHome(): String {
        System.getenv("ANDROID_HOME")?.let { return it }
        File(System.getProperty("user.home"), "Library/Android/sdk").takeIf { it.exists() }?.let { return it.absolutePath }
        File(System.getProperty("user.home"), "Android/sdk").takeIf { it.exists() }?.let { return it.absolutePath }
        error("ANDROID_HOME is not set and could not be auto-detected.")
    }
}
