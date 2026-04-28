package com.github.kvn.gradle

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
            // pull may fail for tags or detached commits — that's expected
            val pullResult = execOps.exec {
                commandLine("git", "-C", dir.absolutePath, "pull", "origin", ref)
                isIgnoreExitValue = true
            }
            if (pullResult.exitValue != 0) {
                logger.warn("git pull failed (exit ${pullResult.exitValue}) — may be a tag or detached ref, continuing.")
            }
        } else {
            logger.lifecycle("Cloning ${repoUrl.get()} (ref: $ref) → ${dir.absolutePath}")
            dir.parentFile?.mkdirs()
            execOps.exec {
                commandLine("git", "clone", "--depth", "1", "--branch", ref, repoUrl.get(), dir.absolutePath)
            }
        }
    }

    private fun git(dir: File, vararg args: String) {
        execOps.exec { commandLine("git", "-C", dir.absolutePath, *args) }
    }
}
