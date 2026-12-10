package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.io.File
import javax.inject.Inject

/**
 * Builds one shoes release asset from source, with the script of the `kvn`
 * branch that CI runs for it, so what it makes is the asset the release
 * would have carried: `kvn/scripts/build-android.sh` makes
 * `shoes-release.aar`, `build-desktop.sh` the `shoesd-<os>-<arch>.tar.gz`.
 * [DownloadShoesAssetTask] then installs it as it would the download.
 *
 * Builds [sourceDir] when set, or else the tag of the pinned [version],
 * cloned once into [cloneDir]. Cargo keeps its own target directory in
 * either, so a second build compiles only what changed.
 */
@DisableCachingByDefault(because = "A native build outside Gradle; cargo keeps its own cache")
abstract class BuildShoesAssetTask : DefaultTask() {
    @get:Inject
    abstract val execOps: ExecOperations

    /** GitHub repository in `owner/name` form, cloned when there is no [sourceDir]. */
    @get:Input
    abstract val repo: Property<String>

    /** The pinned release, without the leading `v`. */
    @get:Input
    abstract val version: Property<String>

    /** A shoes checkout to build instead of the pinned tag. */
    @get:Internal
    abstract val sourceDir: DirectoryProperty

    /**
     * The files of [sourceDir] the build reads, so an edit there builds
     * again. Empty for the pinned tag, which [version] already stands for.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** Where pinned tags are cloned, one directory each. */
    @get:Internal
    abstract val cloneDir: DirectoryProperty

    /** The script in `kvn/scripts/`. */
    @get:Input
    abstract val script: Property<String>

    /** What the script leaves in `kvn/output/`, a release asset's name. */
    @get:Input
    abstract val asset: Property<String>

    /** [SHOES_TOOLCHAIN_PROPERTY]. */
    @get:Optional
    @get:Input
    abstract val toolchain: Property<String>

    /** The Android SDK, from `local.properties`, for `build-android.sh`. */
    @get:Optional
    @get:Input
    abstract val androidSdk: Property<String>

    /** KVN's own `gradlew`, which `build-android.sh` assembles the AAR with. */
    @get:Internal
    abstract val gradlew: RegularFileProperty

    @get:OutputFile
    abstract val builtAsset: RegularFileProperty

    @TaskAction
    fun build() {
        val local = sourceDir.orNull?.asFile
        val root = local ?: checkout()
        logger.lifecycle("shoes: building ${asset.get()} from $root")
        execOps.exec {
            commandLine("bash", "kvn/scripts/${script.get()}")
            workingDir = root
            environment(buildEnvironment(pinned = local == null))
        }
        val made = root.resolve("kvn/output/${asset.get()}")
        check(made.isFile) { "kvn/scripts/${script.get()} did not make ${made.absolutePath}" }
        made.copyTo(builtAsset.get().asFile, overwrite = true)
    }

    private fun buildEnvironment(pinned: Boolean): Map<String, String> =
        buildMap {
            put("PATH", shoesBuildPath(File(System.getProperty("user.home")), System.getenv("PATH")))
            put("GRADLE", gradlew.get().asFile.absolutePath)
            put("JAVA_HOME", System.getProperty("java.home"))
            toolchain.orNull?.let { put("RUSTUP_TOOLCHAIN", it) }
            if (System.getenv("ANDROID_HOME") == null) androidSdk.orNull?.let { put("ANDROID_HOME", it) }
            // The daemon reports the version it is built with, and the
            // packaging checks hold it to the pinned one. Only the pinned tag
            // is that release; a checkout reports 0.0.0.
            if (pinned) put("KVN_VERSION", version.get())
        }

    /** The pinned tag's source, cloned on first use. */
    private fun checkout(): File {
        val tag = shoesSourceTag(version.get())
        val dir = cloneDir.get().asFile.resolve("$tag/shoes")
        // Written last, so a clone cut short is cloned again.
        val done = dir.resolve(".kvn-checkout")
        if (done.isFile) return dir
        dir.deleteRecursively()
        dir.parentFile.mkdirs()
        logger.lifecycle("shoes: cloning $tag of ${repo.get()}")
        execOps.exec {
            commandLine(
                "git",
                "-c",
                "advice.detachedHead=false",
                "clone",
                "--quiet",
                "--depth",
                "1",
                "--branch",
                tag,
                "https://github.com/${repo.get()}.git",
                dir.absolutePath,
            )
        }
        done.writeText(tag)
        return dir
    }
}

/**
 * Lets one shoes build run at a time. Builds of the pinned tag share its
 * clone, and two that start together would both clone it into the same
 * directory; cargo would hold one behind the other on its target directory
 * anyway.
 */
abstract class ShoesBuildLock : BuildService<BuildServiceParameters.None>

/**
 * The files of a shoes checkout that a build reads: the crate, the `kvn`
 * directory without what the scripts write into it, and the manifests.
 */
internal val SHOES_SOURCE_INCLUDES =
    listOf("src/**", "kvn/**", "include/**", "Cargo.toml", "Cargo.lock", "build.rs", "cbindgen.toml", "Package.swift")

internal val SHOES_SOURCE_EXCLUDES =
    listOf(
        "kvn/output/**",
        "kvn/android/build/**",
        "kvn/android/.gradle/**",
        "kvn/android/src/main/jniLibs/**",
        "**/target/**",
        "**/.build/**",
    )
