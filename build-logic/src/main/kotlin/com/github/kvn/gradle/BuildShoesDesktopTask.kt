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
import javax.inject.Inject

abstract class BuildShoesDesktopTask : DefaultTask() {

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
     * Narrow file set for up-to-date checks — only Rust sources and Cargo
     * manifests. Avoids hashing the massive target/ dir.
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

        val cargo = RustToolchain.cargo
        val path  = RustToolchain.augmentedPath
        logger.lifecycle("cargo: $cargo")

        val binaryName = if (System.getProperty("os.name").lowercase().startsWith("win")) "shoes.exe" else "shoes"

        logger.lifecycle("Building shoes desktop binary...")
        execOps.exec {
            workingDir(srcDir)
            commandLine(cargo, "build", "--release")
            environment("PATH", path)
        }

        val binary = srcDir.resolve("target/release/$binaryName")
        check(binary.exists()) { "shoes binary not found at ${binary.absolutePath}" }

        binary.copyTo(outDir.resolve(binaryName), overwrite = true)
        outDir.resolve(binaryName).setExecutable(true)
        logger.lifecycle("Desktop binary → ${outDir.resolve(binaryName)}")
    }
}
