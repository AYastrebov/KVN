package com.github.kvn.gradle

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
 * Builds the shoes iOS XCFramework by delegating to `scripts/build-ios.sh`
 * from the shoes repository. Requires Rust + rustup, Xcode (macOS only).
 * If cbindgen is installed it regenerates `include/shoes.h`; otherwise uses
 * the checked-in header.
 */
abstract class BuildShoesIosTask : DefaultTask() {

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

        check("mac" in System.getProperty("os.name").lowercase()) {
            "iOS build requires macOS with Xcode installed."
        }

        val script = srcDir.resolve("scripts/build-ios.sh")
        check(script.exists()) { "build-ios.sh not found at ${script.absolutePath}" }

        val augmentedPath = RustToolchain.augmentedPath
        logger.lifecycle("cargo:  ${RustToolchain.cargo}")

        execOps.exec {
            commandLine("bash", script.absolutePath)
            workingDir(srcDir)
            environment("PATH", augmentedPath)
        }

        // Script outputs to shoes/output/ios/Shoes.xcframework
        val xcframework = srcDir.resolve("output/ios/Shoes.xcframework")
        check(xcframework.exists()) { "XCFramework not found at ${xcframework.absolutePath}" }

        val dest = outDir.resolve("Shoes.xcframework")
        dest.deleteRecursively()
        outDir.mkdirs()
        xcframework.copyRecursively(dest, overwrite = true)
        logger.lifecycle("iOS XCFramework → ${dest.absolutePath}")
    }
}
