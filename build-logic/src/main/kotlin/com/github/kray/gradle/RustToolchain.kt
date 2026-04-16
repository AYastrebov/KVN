package com.github.kray.gradle

import java.io.File

/**
 * Resolves absolute paths to Rust toolchain binaries so Gradle tasks can find
 * `cargo`, `rustup`, and `cargo-ndk` regardless of how the daemon was started.
 *
 * Search order:
 * 1. `~/.cargo/bin`   — standard `rustup` installation
 * 2. `/opt/homebrew/bin` — Homebrew (macOS arm64)
 * 3. `/usr/local/bin` — Homebrew (macOS x86_64) / Linux system packages
 */
object RustToolchain {

    private val searchDirs by lazy {
        listOf(
            File(System.getProperty("user.home"), ".cargo/bin"),
            File("/opt/homebrew/bin"),
            File("/usr/local/bin"),
        )
    }

    /** Full path to the `cargo` binary. */
    val cargo: String by lazy { resolve("cargo") }

    /** Full path to the `rustup` binary. */
    val rustup: String by lazy { resolve("rustup") }

    /** Full path to `cargo-ndk`, or falls back to running `cargo ndk` via [cargo]. */
    val cargoNdk: String by lazy { resolve("cargo-ndk", fallback = null) ?: cargo }

    /**
     * Returns an augmented PATH string that prepends the resolved bin directory
     * so that child processes (e.g. build scripts called by cargo) can also find tools.
     */
    val augmentedPath: String by lazy {
        val binDir = searchDirs.firstOrNull { it.resolve("cargo").exists() }?.absolutePath ?: ""
        val existing = System.getenv("PATH") ?: ""
        if (binDir.isEmpty()) existing else "$binDir:$existing"
    }

    private fun resolve(binary: String, fallback: String? = binary): String {
        return searchDirs
            .map { it.resolve(binary) }
            .firstOrNull { it.exists() }
            ?.absolutePath
            ?: fallback
            ?: error(
                "Cannot find '$binary'. Make sure Rust is installed:\n" +
                "  curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh"
            )
    }
}
