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
 * Builds the shoes iOS XCFramework by delegating to `scripts/build-ios.sh`
 * from the shoes repository. Requires Rust + rustup, Xcode (macOS only).
 * If cbindgen is installed it regenerates `include/shoes.h`; otherwise uses
 * the checked-in header.
 */
abstract class BuildShoesIosTask : DefaultTask() {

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
        outDir.mkdirs()

        // Only re-copy the ~244 MB xcframework if the source is actually newer.
        // Compare the newest file timestamp in the source tree against the dest.
        val srcNewest = xcframework.walk().filter { it.isFile }.maxOfOrNull { it.lastModified() } ?: 0L
        val destNewest = if (dest.exists()) {
            dest.walk().filter { it.isFile }.maxOfOrNull { it.lastModified() } ?: 0L
        } else 0L

        if (srcNewest > destNewest) {
            dest.deleteRecursively()
            xcframework.copyRecursively(dest, overwrite = true)
            logger.lifecycle("iOS XCFramework → ${dest.absolutePath}")
        } else {
            logger.lifecycle("iOS XCFramework unchanged, skipping copy.")
        }
    }
}
