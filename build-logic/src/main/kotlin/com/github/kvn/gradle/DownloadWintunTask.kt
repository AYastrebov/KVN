package com.github.kvn.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import javax.inject.Inject

/**
 * Fetches WireGuard's signed `wintun.dll` for the Windows installer.
 *
 * shoes deliberately does not ship it -- it is WireGuard's binary under its
 * own license -- and `shoesd install` copies it from beside `shoesd.exe`, so
 * the packager supplies it: KVN's MSI. The license permits that
 * redistribution only unmodified and "alongside other software that uses the
 * Software only via the Permitted API", which `shoesd` is; its text travels
 * next to the DLL as `wintun-LICENSE.txt`.
 *
 * Unlike the shoes assets there is no release metadata to check against, so
 * the zip's SHA-256 is pinned here and enforced: a mismatch fails the build,
 * never warns. shoes additionally verifies the DLL's Authenticode signer when
 * loading it, so a substituted DLL is refused at runtime as well.
 *
 * Installed under `desktopApp/daemon/windows-<arch>/` rather than beside
 * `shoesd.exe` in `windows/`: the DLL is per-architecture, which is exactly
 * what Compose's `<os>-<arch>` resource subdirectory is for, and
 * `downloadShoesDaemon` owns `windows/` and clears it on every unpack.
 */
abstract class DownloadWintunTask : DefaultTask() {
    @get:Inject
    abstract val archiveOps: ArchiveOperations

    @get:Inject
    abstract val fsOps: FileSystemOperations

    @get:Input
    abstract val url: Property<String>

    /** The zip's SHA-256, lowercase hex. */
    @get:Input
    abstract val sha256: Property<String>

    /** The zip's architecture directory: `amd64` or `arm64`. */
    @get:Input
    abstract val arch: Property<String>

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @get:OutputDirectory
    abstract val installDir: DirectoryProperty

    @TaskAction
    fun install() {
        val expected = sha256.get().lowercase()
        val cached = cacheDir.get().asFile.resolve("wintun-$expected.zip")
        if (!cached.isFile || cached.sha256() != expected) {
            fetch(cached)
        }
        check(cached.sha256() == expected) { "wintun: the cached zip does not match its pinned SHA-256" }

        val staging = File(temporaryDir, "unpack")
        staging.deleteRecursively()
        fsOps.copy {
            from(archiveOps.zipTree(cached))
            into(staging)
        }
        val dll = staging.resolve(wintunDllPath(arch.get()))
        val license = staging.resolve(WINTUN_LICENSE_PATH)
        check(dll.isFile) { "wintun: ${wintunDllPath(arch.get())} is not in the zip" }
        check(license.isFile) { "wintun: $WINTUN_LICENSE_PATH is not in the zip" }

        val target = installDir.get().asFile
        target.deleteRecursively()
        target.mkdirs()
        dll.copyTo(target.resolve("wintun.dll"), overwrite = true)
        license.copyTo(target.resolve("wintun-LICENSE.txt"), overwrite = true)
        logger.lifecycle("wintun → ${target.resolve("wintun.dll").absolutePath}")
    }

    private fun fetch(destination: File) {
        logger.lifecycle("Downloading ${url.get()}")
        destination.parentFile.mkdirs()
        val partial = File(destination.parentFile, "${destination.name}.part")
        partial.delete()
        val connection = URI(url.get()).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MILLIS
        connection.readTimeout = TIMEOUT_MILLIS
        check(connection.responseCode == HttpURLConnection.HTTP_OK) {
            "HTTP ${connection.responseCode} for ${url.get()}"
        }
        val actual = connection.inputStream.use { partial.writeHashed(it) }
        check(actual == sha256.get().lowercase()) {
            "wintun: checksum mismatch for ${url.get()}: expected ${sha256.get()}, got $actual"
        }
        destination.delete()
        check(partial.renameTo(destination)) { "Could not move ${partial.absolutePath} → ${destination.absolutePath}" }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 60_000
    }
}

/** Where the license sits inside the official zip. */
internal const val WINTUN_LICENSE_PATH = "wintun/LICENSE.txt"

/** Where the DLL for [arch] sits inside the official zip. */
internal fun wintunDllPath(arch: String): String = "wintun/bin/$arch/wintun.dll"

/**
 * The wintun zip's architecture directory for this host, or null where there
 * is no Windows daemon to pair it with.
 *
 * Keyed on the host for the reason [daemonAssetName] is: jpackage packages for
 * the machine it runs on.
 */
internal fun wintunArch(
    osName: String,
    arch: String,
): String? =
    when {
        !osName.startsWith("Windows") -> null
        arch in setOf("amd64", "x86_64") -> "amd64"
        arch == "aarch64" -> "arm64"
        else -> null
    }

/**
 * Compose's `<os>-<arch>` resource subdirectory for this host's Windows
 * architecture -- the directory `prepareAppResources` syncs alongside
 * `windows/`. Mirrors Compose's own target ids (`windows-x64`,
 * `windows-arm64`).
 */
internal fun wintunResourceSubdir(wintunArch: String): String =
    when (wintunArch) {
        "amd64" -> "windows-x64"
        else -> "windows-$wintunArch"
    }
