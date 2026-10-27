package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.reflect.TypeOf
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

/**
 * Gives a project `kvnVersion`, a [Provider] of the [KvnVersion] for this
 * checkout, and on the root project registers `syncIosVersion`, which writes
 * it where the Xcode project reads it.
 *
 * The version is the catalog's `kvn` entry; the build number, the commit and
 * whether this is a release come from git, through providers so the
 * configuration cache stays valid until HEAD moves. Applied by every app
 * module that reports or packages a version, so they all read one value.
 */
class KvnVersionPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val version =
            project.extensions
                .getByType(VersionCatalogsExtension::class.java)
                .named("libs")
                .findVersion("kvn")
                .orElseThrow { IllegalStateException("gradle/libs.versions.toml has no `kvn` version") }
                .requiredVersion
        val root = project.rootDir

        fun git(vararg args: String): Provider<String> =
            project.providers.of(GitOutput::class.java) {
                parameters.workingDir.set(root)
                parameters.args.set(args.toList())
            }

        val count = git("rev-list", "--count", "HEAD")
        val commit = git("rev-parse", "--short", "HEAD")
        val tags = git("tag", "--points-at", "HEAD")
        val kvnVersion = count.zip(commit) { c, h -> c to h }.zip(tags) { (c, h), t -> kvnVersionOf(version, c, h, t) }
        // Typed, so build scripts get a `kvnVersion: Provider<KvnVersion>` accessor.
        project.extensions.add(object : TypeOf<Provider<KvnVersion>>() {}, KVN_VERSION_EXTENSION, kvnVersion)

        if (project == project.rootProject) {
            project.tasks.register("syncIosVersion", SyncIosVersion::class.java) {
                description = "Write the version for the Xcode project to iosApp/Configuration"
                group = "build"
                xcconfig.set(kvnVersion.map(::iosVersionXcconfig))
                output.set(project.layout.projectDirectory.file("iosApp/Configuration/Version.generated.xcconfig"))
            }
        }
    }

    companion object {
        const val KVN_VERSION_EXTENSION = "kvnVersion"
    }
}

/**
 * What `git <args>` printed, or `""` when it failed — including when git
 * could not even be started (not installed, not on PATH), which
 * `providers.exec` reports by throwing rather than with an exit value. A
 * [ValueSource], so the configuration cache still re-runs it each build.
 */
abstract class GitOutput
    @Inject
    constructor(
        private val execOperations: ExecOperations,
    ) : ValueSource<String, GitOutput.Parameters> {
        interface Parameters : ValueSourceParameters {
            val workingDir: Property<File>
            val args: ListProperty<String>
        }

        override fun obtain(): String =
            runCatching {
                val out = ByteArrayOutputStream()
                val result =
                    execOperations.exec {
                        workingDir = parameters.workingDir.get()
                        commandLine(listOf("git") + parameters.args.get())
                        standardOutput = out
                        errorOutput = ByteArrayOutputStream()
                        isIgnoreExitValue = true
                    }
                if (result.exitValue == 0) out.toString() else ""
            }.getOrDefault("")
    }

/** Writes [xcconfig] to [output] when it changed; Xcode reads it through `Version.xcconfig`. */
abstract class SyncIosVersion : DefaultTask() {
    @get:Input
    abstract val xcconfig: Property<String>

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun write() {
        val file = output.get().asFile
        val text = xcconfig.get()
        if (!file.isFile || file.readText() != text) file.writeText(text)
    }
}
