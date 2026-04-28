package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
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

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val shoesDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val srcDir = shoesDir.get().asFile
        val outDir = outputDir.get().asFile
        outDir.mkdirs()

        val script = srcDir.resolve("scripts/build-android.sh")
        check(script.exists()) { "build-android.sh not found at ${script.absolutePath}" }

        // Augment PATH with Rust toolchain + a gradle binary from the running distribution
        val gradleBin = resolveGradleBin()
        val augmentedPath = "${gradleBin.parent}:${RustToolchain.augmentedPath}"

        logger.lifecycle("cargo:  ${RustToolchain.cargo}")
        logger.lifecycle("gradle: ${gradleBin.absolutePath}")

        execOps.exec {
            commandLine("bash", script.absolutePath)
            workingDir(srcDir)
            environment("PATH", augmentedPath)
            environment("ANDROID_HOME", resolveAndroidHome())
        }

        // Script outputs to shoes/output/android/shoes-release.aar
        val aar = srcDir.resolve("output/android/shoes-release.aar")
        check(aar.exists()) { "AAR not found at ${aar.absolutePath}" }
        aar.copyTo(outDir.resolve("shoes-release.aar"), overwrite = true)
        logger.lifecycle("Android AAR → ${outDir.resolve("shoes-release.aar")}")
    }

    private fun resolveGradleBin(): File {
        // Try GRADLE_HOME env (set by some CI environments)
        System.getenv("GRADLE_HOME")?.let { home ->
            File(home, "bin/gradle").takeIf { it.exists() }?.let { return it }
        }
        // Search Gradle wrapper distributions cached in GRADLE_USER_HOME
        val gradleUserHome = System.getenv("GRADLE_USER_HOME")
            ?: "${System.getProperty("user.home")}/.gradle"
        File(gradleUserHome, "wrapper/dists")
            .walkTopDown()
            .maxDepth(5)
            .filter { it.name == "gradle" && it.canExecute() && !it.isDirectory }
            .firstOrNull()
            ?.let { return it }
        // Last resort: assume it is already on PATH
        return File("gradle")
    }

    private fun resolveAndroidHome(): String {
        System.getenv("ANDROID_HOME")?.let { return it }
        File(System.getProperty("user.home"), "Library/Android/sdk").takeIf { it.exists() }?.let { return it.absolutePath }
        File(System.getProperty("user.home"), "Android/sdk").takeIf { it.exists() }?.let { return it.absolutePath }
        error("ANDROID_HOME is not set and could not be auto-detected.")
    }
}
