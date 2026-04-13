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

abstract class BuildXrayAndroidTask : DefaultTask() {

    @get:Inject
    abstract val execOps: ExecOperations

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libXrayDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val srcDir = libXrayDir.get().asFile
        val outDir = outputDir.get().asFile
        outDir.mkdirs()

        val goBinPath = goPathBin()
        ensureGomobile(goBinPath)

        logger.lifecycle("Building Android AAR...")
        execOps.exec {
            workingDir(srcDir)
            commandLine("python3", "build/main.py", "android")
            environment("PATH", "$goBinPath:${System.getenv("PATH")}")
        }

        val aar = srcDir.resolve("libXray.aar")
        check(aar.exists()) { "libXray.aar not found at ${aar.absolutePath}" }

        aar.copyTo(outDir.resolve("libXray.aar"), overwrite = true)
        logger.lifecycle("Android AAR → ${outDir.resolve("libXray.aar")}")
    }

    private fun ensureGomobile(goBinPath: String) {
        if (!java.io.File(goBinPath, "gomobile").exists()) {
            logger.lifecycle("Installing gomobile...")
            execOps.exec { commandLine("go", "install", "golang.org/x/mobile/cmd/gomobile@latest") }
            execOps.exec { commandLine("$goBinPath/gomobile", "init") }
        }
    }

    private fun goPathBin(): String {
        val proc = ProcessBuilder("go", "env", "GOPATH").start()
        return proc.inputStream.bufferedReader().readText().trim() + "/bin"
    }
}
