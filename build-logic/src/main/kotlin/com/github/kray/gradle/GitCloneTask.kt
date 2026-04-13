package com.github.kray.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

abstract class GitCloneTask : DefaultTask() {

    @get:Inject
    abstract val execOps: ExecOperations

    @get:Input
    abstract val repoUrl: Property<String>

    @get:Input
    abstract val gitRef: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun execute() {
        val dir = outputDir.get().asFile
        val ref = gitRef.get()

        if (dir.resolve(".git").exists()) {
            logger.lifecycle("Updating ${dir.name} (ref: $ref)...")
            git(dir, "fetch", "origin")
            git(dir, "checkout", ref)
            runCatching { git(dir, "pull", "origin", ref) }
        } else {
            logger.lifecycle("Cloning ${repoUrl.get()} → ${dir.absolutePath}")
            dir.parentFile?.mkdirs()
            execOps.exec { commandLine("git", "clone", repoUrl.get(), dir.absolutePath) }
            git(dir, "checkout", ref)
        }
    }

    private fun git(dir: File, vararg args: String) {
        execOps.exec { commandLine("git", "-C", dir.absolutePath, *args) }
    }
}
