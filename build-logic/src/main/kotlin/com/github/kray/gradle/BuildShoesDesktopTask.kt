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

        val cargo = RustToolchain.cargo
        val path  = RustToolchain.augmentedPath
        logger.lifecycle("cargo: $cargo")

        val binaryName = if ("win" in System.getProperty("os.name").lowercase()) "shoes.exe" else "shoes"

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
