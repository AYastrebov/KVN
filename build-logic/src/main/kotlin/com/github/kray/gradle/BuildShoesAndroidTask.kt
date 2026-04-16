package com.github.kray.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

/**
 * Builds the shoes Android AAR.
 *
 * Steps:
 * 1. Resolve Android NDK path
 * 2. Install cargo-ndk if missing
 * 3. Add Rust targets for arm64-v8a and armeabi-v7a
 * 4. `cargo ndk` → .so files into shoes/android/src/main/jniLibs/
 * 5. `./gradlew assembleRelease` in shoes/android/
 * 6. Copy shoes-release.aar → androidApp/libs/
 *
 * Requires: Rust + rustup, Android NDK, Java 17+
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

        val ndkPath = resolveNdkPath()
        logger.lifecycle("Using NDK: $ndkPath")

        ensureCargoNdk()

        logger.lifecycle("Adding Android Rust targets...")
        execOps.exec {
            commandLine("rustup", "target", "add",
                "aarch64-linux-android",
                "armv7-linux-androideabi")
        }

        val jniLibsDir = srcDir.resolve("android/src/main/jniLibs")
        jniLibsDir.deleteRecursively()

        logger.lifecycle("Building .so files with cargo-ndk...")
        execOps.exec {
            workingDir(srcDir)
            commandLine(
                "cargo", "ndk",
                "-t", "arm64-v8a",
                "-t", "armeabi-v7a",
                "-P", "21",
                "-o", jniLibsDir.absolutePath,
                "--", "build", "--release", "--lib"
            )
            environment("ANDROID_NDK_HOME", ndkPath)
        }

        logger.lifecycle("Building AAR with Gradle...")
        val androidDir = srcDir.resolve("android")
        val gradlew = androidDir.resolve("gradlew")
        val gradleCmd = if (gradlew.exists()) {
            gradlew.setExecutable(true)
            gradlew.absolutePath
        } else {
            "gradle"
        }

        execOps.exec {
            workingDir(androidDir)
            commandLine(gradleCmd, "assembleRelease", "--no-daemon")
            environment("ANDROID_HOME", resolveAndroidHome())
            environment("ANDROID_NDK_HOME", ndkPath)
        }

        val aar = androidDir.resolve("build/outputs/aar")
            .listFiles { f -> f.name.endsWith("-release.aar") }
            ?.firstOrNull()
            ?: error("AAR not found in ${androidDir.resolve("build/outputs/aar")}")

        aar.copyTo(outDir.resolve("shoes-release.aar"), overwrite = true)
        logger.lifecycle("Android AAR → ${outDir.resolve("shoes-release.aar")}")
    }

    private fun resolveNdkPath(): String {
        System.getenv("ANDROID_NDK_HOME")?.let { return it }
        System.getenv("NDK_HOME")?.let { return it }

        val androidHome = resolveAndroidHome()
        val ndkDir = java.io.File(androidHome, "ndk")
        if (ndkDir.exists()) {
            return ndkDir.listFiles()
                ?.filter { it.isDirectory }
                ?.sortedBy { it.name }
                ?.lastOrNull()
                ?.absolutePath
                ?: error("No NDK version found in $ndkDir")
        }
        error(
            "Android NDK not found. Set ANDROID_NDK_HOME, e.g.:\n" +
            "  export ANDROID_NDK_HOME=\$HOME/Library/Android/sdk/ndk/28.1.13356709"
        )
    }

    private fun resolveAndroidHome(): String {
        System.getenv("ANDROID_HOME")?.let { return it }
        val mac = java.io.File(System.getProperty("user.home"), "Library/Android/sdk")
        if (mac.exists()) return mac.absolutePath
        val linux = java.io.File(System.getProperty("user.home"), "Android/sdk")
        if (linux.exists()) return linux.absolutePath
        error("ANDROID_HOME is not set and could not be auto-detected.")
    }

    private fun ensureCargoNdk() {
        val result = execOps.exec {
            commandLine("cargo", "ndk", "--version")
            isIgnoreExitValue = true
        }
        if (result.exitValue != 0) {
            logger.lifecycle("Installing cargo-ndk...")
            execOps.exec { commandLine("cargo", "install", "cargo-ndk") }
        }
    }
}
