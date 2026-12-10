package com.github.kvn.gradle

import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import javax.inject.Inject

/**
 * Downloads a prebuilt shoes artifact from a GitHub release and installs it
 * into the platform's expected location.
 *
 * No Rust, cargo-ndk, NDK or Xcode toolchain is needed to get a working
 * shoes engine into the project this way. With [BUILD_SHOES_PROPERTY] on,
 * [builtAsset] holds the asset [BuildShoesAssetTask] built instead, and the
 * download is skipped; it is installed just the same.
 *
 * Downloads are cached per release tag under the Gradle user home, so a
 * `clean` (or switching branches back and forth) does not re-fetch the
 * 79 MB XCFramework. The SHA-256 published in the release metadata is
 * verified on download.
 */
abstract class DownloadShoesAssetTask : DefaultTask() {
    @get:Inject
    abstract val archiveOps: ArchiveOperations

    @get:Inject
    abstract val fsOps: FileSystemOperations

    /** GitHub repository in `owner/name` form. */
    @get:Input
    abstract val repo: Property<String>

    /** Release version, without the leading `v`. */
    @get:Input
    abstract val version: Property<String>

    /** Release asset file name, e.g. `shoes-release.aar`. */
    @get:Input
    abstract val assetName: Property<String>

    /** True when the asset is a zip whose contents should be extracted into [installDir]. */
    @get:Input
    abstract val unpack: Property<Boolean>

    /**
     * Shared download cache. @Internal — its contents are an implementation
     * detail; up-to-date checks key off [version] and [installDir].
     */
    @get:Internal
    abstract val cacheDir: DirectoryProperty

    /**
     * Directory the artifact is installed into. Dedicated to shoes — Gradle
     * treats it as task output and cleans stale contents.
     */
    @get:OutputDirectory
    abstract val installDir: DirectoryProperty

    /**
     * A file to install in place of the release asset — a locally built
     * daemon, from [LOCAL_DAEMON_PROPERTY]. An input by content, so rebuilding
     * it re-runs the install.
     */
    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val localFile: RegularFileProperty

    /** The name [localFile] is installed under, whatever it is called where it was built. */
    @get:Optional
    @get:Input
    abstract val localFileName: Property<String>

    /** The asset built from source, installed in place of the release's. */
    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val builtAsset: RegularFileProperty

    @TaskAction
    fun download() {
        localFile.orNull?.asFile?.let { local ->
            val installed =
                installLocalFile(local, installDir.get().asFile, localFileName.get(), temporaryDir.resolve("local"))
            logger.warn("shoes: bundling the local build $local as $installed, not release ${releaseTag()}")
            return
        }
        val built = builtAsset.orNull?.asFile
        if (built !=
            null
        ) {
            logger.lifecycle("shoes: installing ${built.name} built from source, not release ${releaseTag()}")
        }
        val asset = built ?: releaseAsset()
        val target = installDir.get().asFile
        if (unpack.get()) unpackInto(asset, target) else copyInto(asset, target)
    }

    /** The release's asset, from the cache or else downloaded into it. */
    private fun releaseAsset(): File {
        val tag = releaseTag()
        val asset = assetName.get()
        val cached =
            cacheDir
                .get()
                .asFile
                .resolve(tag)
                .resolve(asset)
        if (cached.exists()) {
            logger.lifecycle("shoes $tag: using cached $asset")
        } else {
            fetch(tag, asset, cached)
        }
        return cached
    }

    private fun releaseTag(): String = version.get().let { if (it.startsWith("v")) it else "v$it" }

    private fun fetch(
        tag: String,
        asset: String,
        destination: File,
    ) {
        val url = "https://github.com/${repo.get()}/releases/download/$tag/$asset"
        logger.lifecycle("Downloading $url")

        destination.parentFile.mkdirs()
        val partial = File(destination.parentFile, "${destination.name}.part")
        partial.delete()

        val sha256 = open(url).inputStream.use { input -> partial.writeHashed(input) }

        verify(tag, asset, sha256)
        check(partial.renameTo(destination)) { "Could not move ${partial.absolutePath} → ${destination.absolutePath}" }
    }

    /**
     * Compares the downloaded bytes against the digest GitHub publishes in the
     * release metadata. If that metadata is unreachable (offline, API rate
     * limit) the download still proceeds — it arrived over TLS from github.com
     * — but the skipped check is logged rather than hidden.
     */
    private fun verify(
        tag: String,
        asset: String,
        actual: String,
    ) {
        val expected = publishedSha256(tag, asset)
        if (expected == null) {
            logger.warn(
                "shoes $tag: could not read release metadata — " +
                    "checksum NOT verified for $asset (sha256 $actual)",
            )
            return
        }
        check(expected.equals(actual, ignoreCase = true)) {
            "Checksum mismatch for $asset ($tag): expected $expected, got $actual"
        }
        logger.lifecycle("shoes $tag: $asset checksum verified")
    }

    private fun publishedSha256(
        tag: String,
        asset: String,
    ): String? =
        runCatching {
            val url = "https://api.github.com/repos/${repo.get()}/releases/tags/$tag"
            val body =
                open(url, accept = "application/vnd.github+json")
                    .inputStream
                    .bufferedReader()
                    .use { it.readText() }
            val release = JsonSlurper().parseText(body) as Map<*, *>
            val assets = release["assets"] as? List<*> ?: return@runCatching null
            assets
                .filterIsInstance<Map<*, *>>()
                .firstOrNull { it["name"] == asset }
                ?.get("digest") as? String
        }.getOrNull()?.removePrefix("sha256:")

    private fun open(
        url: String,
        accept: String? = null,
    ): HttpURLConnection {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MILLIS
        connection.readTimeout = TIMEOUT_MILLIS
        connection.instanceFollowRedirects = true
        accept?.let { connection.setRequestProperty("Accept", it) }
        // Raises the anonymous API rate limit when a token happens to be around.
        System
            .getenv("GITHUB_TOKEN")
            ?.takeIf { it.isNotBlank() }
            ?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        check(connection.responseCode == HttpURLConnection.HTTP_OK) {
            "HTTP ${connection.responseCode} for $url"
        }
        return connection
    }

    private fun copyInto(
        source: File,
        target: File,
    ) {
        target.mkdirs()
        source.copyTo(target.resolve(source.name), overwrite = true)
        logger.lifecycle("shoes → ${target.resolve(source.name).absolutePath}")
    }

    private fun unpackInto(
        archive: File,
        target: File,
    ) {
        val staging = File(temporaryDir, "unpack")
        staging.deleteRecursively()
        fsOps.copy {
            // tarTree detects gzip from the extension; zipTree cannot read a
            // tarball at all, which is why the daemon asset needs this branch
            // rather than the one the release zips take.
            from(if (isTarball(archive.name)) archiveOps.tarTree(archive) else archiveOps.zipTree(archive))
            into(staging)
        }

        val payload = payloadOf(staging)

        target.deleteRecursively()
        target.mkdirs()
        val installed = target.resolve(payload.name)
        if (payload.isDirectory) {
            payload.copyRecursively(installed, overwrite = true)
        } else {
            payload.copyTo(installed, overwrite = true)
            // `File.copyTo` copies bytes, not mode. The daemon asset is an
            // executable, and one installed without its execute bit fails at
            // `pkexec` with an error naming permissions rather than the cause.
            check(installed.setExecutable(true, false)) {
                "could not make ${installed.absolutePath} executable"
            }
        }
        logger.lifecycle("shoes → ${installed.absolutePath}")
    }

    private companion object {
        const val TIMEOUT_MILLIS = 60_000
    }
}

private const val BUFFER_BYTES = 1 shl 16
private const val BYTE_MASK = 0xFF
private const val HEX_RADIX = 16

/**
 * Streams [input] into this file, returning the SHA-256 of the bytes written.
 *
 * Top-level so every download task hashes the same way: the shoes assets
 * verify against the digest GitHub publishes, wintun against a pinned one.
 */
internal fun File.writeHashed(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    outputStream().use { output ->
        val buffer = ByteArray(BUFFER_BYTES)
        var read = input.read(buffer)
        while (read >= 0) {
            digest.update(buffer, 0, read)
            output.write(buffer, 0, read)
            read = input.read(buffer)
        }
    }
    return digest.digest().toHex()
}

/** The SHA-256 of a file already on disk, for re-checking a cached download. */
internal fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(BUFFER_BYTES)
        var read = input.read(buffer)
        while (read >= 0) {
            digest.update(buffer, 0, read)
            read = input.read(buffer)
        }
    }
    return digest.digest().toHex()
}

private fun ByteArray.toHex(): String =
    joinToString("") { byte ->
        (byte.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0')
    }

/**
 * The one thing an unpacked archive is expected to contain.
 *
 * Both asset shapes are legitimate: the release zips wrap their contents in a
 * directory, and the daemon tarball is a bare executable. What is not
 * legitimate is more than one entry, or none — that means the asset is not
 * what the task was told it was, and installing part of it silently is worse
 * than stopping.
 */
internal fun payloadOf(staging: File): File =
    staging.listFiles()?.singleOrNull()
        ?: error("Expected exactly one entry at the root of the archive, found ${staging.listFiles()?.size ?: 0}")

/**
 * Installs [source] as the only file in [targetDir], named [name], executable.
 *
 * The local-daemon counterpart of unpacking the release tarball: the same
 * single executable in the same place, so nothing downstream can tell which
 * one it got except by asking it its version.
 *
 * [source] is copied aside into [scratch] before [targetDir] is cleared: it
 * may live there already — `-Pkvn.shoes.localDaemon=desktopApp/daemon/macos/shoesd`,
 * or a link into it — and clearing first would delete the file being
 * installed.
 */
internal fun installLocalFile(
    source: File,
    targetDir: File,
    name: String,
    scratch: File,
): File {
    check(source.isFile) { "-P$LOCAL_DAEMON_PROPERTY names $source, which is not a file" }
    scratch.mkdirs()
    val staged = source.copyTo(scratch.resolve(name), overwrite = true)
    targetDir.deleteRecursively()
    targetDir.mkdirs()
    val installed = targetDir.resolve(name)
    staged.copyTo(installed, overwrite = true)
    check(installed.setExecutable(true, false)) { "could not make ${installed.absolutePath} executable" }
    return installed
}

/**
 * Whether [name] is a gzip tarball rather than a zip.
 *
 * Top-level, like [payloadOf], and for the same reason: it is a pure decision
 * about a string with nothing to do with the task's state, and
 * [DownloadShoesAssetTask] sits at detekt's function ceiling — a member that
 * never touches `this` is the one to move out.
 */
internal fun isTarball(name: String): Boolean = name.endsWith(".tar.gz") || name.endsWith(".tgz")
