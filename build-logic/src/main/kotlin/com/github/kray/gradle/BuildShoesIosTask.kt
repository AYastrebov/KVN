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
        val cargo  = RustToolchain.cargo
        val rustup = RustToolchain.rustup
        val path   = RustToolchain.augmentedPath

        val osName = System.getProperty("os.name").lowercase()
        check("mac" in osName || "darwin" in osName) {
            "iOS build requires macOS with Xcode installed."
        }

        logger.lifecycle("cargo: $cargo")
        logger.lifecycle("rustup: $rustup")

        logger.lifecycle("Adding iOS Rust targets...")
        execOps.exec {
            commandLine(rustup, "target", "add",
                "aarch64-apple-ios",
                "aarch64-apple-ios-sim")
            environment("PATH", path)
        }

        val deployTarget = "16.0"

        logger.lifecycle("Building for aarch64-apple-ios (device)...")
        execOps.exec {
            workingDir(srcDir)
            commandLine(cargo, "build", "--release", "--target", "aarch64-apple-ios")
            environment("PATH", path)
            environment("IPHONEOS_DEPLOYMENT_TARGET", deployTarget)
        }

        logger.lifecycle("Building for aarch64-apple-ios-sim (simulator)...")
        execOps.exec {
            workingDir(srcDir)
            commandLine(cargo, "build", "--release", "--target", "aarch64-apple-ios-sim")
            environment("PATH", path)
            environment("IPHONEOS_DEPLOYMENT_TARGET", deployTarget)
        }

        val deviceLib  = srcDir.resolve("target/aarch64-apple-ios/release/libshoes.a")
        val simLib     = srcDir.resolve("target/aarch64-apple-ios-sim/release/libshoes.a")
        val headersDir = srcDir.resolve("include")

        val stageDevice = srcDir.resolve("target/_xcfw_staging/device").also { it.mkdirs() }
        val stageSim    = srcDir.resolve("target/_xcfw_staging/sim").also { it.mkdirs() }
        deviceLib.copyTo(stageDevice.resolve("libshoes.a"), overwrite = true)
        simLib.copyTo(stageSim.resolve("libshoes.a"), overwrite = true)

        val xcframeworkOut = outDir.resolve("Shoes.xcframework")
        xcframeworkOut.deleteRecursively()
        outDir.mkdirs()

        logger.lifecycle("Packaging Shoes.xcframework...")
        execOps.exec {
            commandLine(
                "xcodebuild", "-create-xcframework",
                "-library", stageDevice.resolve("libshoes.a").absolutePath,
                "-headers", headersDir.absolutePath,
                "-library", stageSim.resolve("libshoes.a").absolutePath,
                "-headers", headersDir.absolutePath,
                "-output", xcframeworkOut.absolutePath
            )
        }

        logger.lifecycle("iOS XCFramework → ${xcframeworkOut.absolutePath}")
    }
}
