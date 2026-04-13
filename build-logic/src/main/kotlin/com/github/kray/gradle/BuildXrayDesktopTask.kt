package com.github.kray.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import java.net.URI
import javax.inject.Inject

abstract class BuildXrayDesktopTask : DefaultTask() {

    @get:Inject
    abstract val execOps: ExecOperations

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val xrayCoreDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val srcDir = xrayCoreDir.get().asFile
        val outDir = outputDir.get().asFile
        outDir.mkdirs()

        val (goos, goarch, binaryName) = detectPlatform()

        logger.lifecycle("Building xray-core for $goos/$goarch...")
        execOps.exec {
            workingDir(srcDir)
            commandLine(
                "go", "build",
                "-trimpath",
                "-ldflags", "-s -w",
                "-o", outDir.resolve(binaryName).absolutePath,
                "./main"
            )
            environment("CGO_ENABLED", "0")
            environment("GOOS", goos)
            environment("GOARCH", goarch)
        }

        outDir.resolve(binaryName).setExecutable(true)
        logger.lifecycle("Desktop binary → ${outDir.resolve(binaryName)}")

        downloadGeoData(outDir)
    }

    private fun downloadGeoData(outDir: File) {
        downloadIfMissing(
            outDir.resolve("geoip.dat"),
            "https://github.com/v2fly/geoip/releases/latest/download/geoip.dat"
        )
        downloadIfMissing(
            outDir.resolve("geosite.dat"),
            "https://github.com/v2fly/domain-list-community/releases/latest/download/dlc.dat"
        )
    }

    private fun downloadIfMissing(file: File, url: String) {
        if (!file.exists()) {
            logger.lifecycle("Downloading ${file.name}...")
            URI(url).toURL().openStream().use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        }
    }

    private fun detectPlatform(): Triple<String, String, String> {
        val osName = System.getProperty("os.name").lowercase()
        val arch = System.getProperty("os.arch")

        val goos = when {
            "mac" in osName || "darwin" in osName -> "darwin"
            "linux" in osName -> "linux"
            "win" in osName -> "windows"
            else -> error("Unsupported OS: $osName")
        }

        val goarch = when (arch) {
            "x86_64", "amd64" -> "amd64"
            "aarch64", "arm64" -> "arm64"
            else -> error("Unsupported architecture: $arch")
        }

        val binaryName = if (goos == "windows") "xray.exe" else "xray"
        return Triple(goos, goarch, binaryName)
    }
}
