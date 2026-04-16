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
 * Builds the shoes desktop binary for the host platform.
 *
 * Steps:
 * 1. `cargo build --release` in the shoes source directory
 * 2. Copy `target/release/shoes[.exe]` → `desktopApp/resources/`
 *
 * No geo data files needed — shoes uses YAML config with explicit CIDR rules,
 * not GeoIP/GeoSite dat files.
 *
 * Requires: Rust + rustup
 */
abstract class BuildShoesDesktopTask : DefaultTask() {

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

        val binaryName = if ("win" in System.getProperty("os.name").lowercase()) "shoes.exe" else "shoes"

        logger.lifecycle("Building shoes desktop binary...")
        execOps.exec {
            workingDir(srcDir)
            commandLine("cargo", "build", "--release")
        }

        val binary = srcDir.resolve("target/release/$binaryName")
        check(binary.exists()) { "shoes binary not found at ${binary.absolutePath}" }

        binary.copyTo(outDir.resolve(binaryName), overwrite = true)
        outDir.resolve(binaryName).setExecutable(true)
        logger.lifecycle("Desktop binary → ${outDir.resolve(binaryName)}")
    }
}
