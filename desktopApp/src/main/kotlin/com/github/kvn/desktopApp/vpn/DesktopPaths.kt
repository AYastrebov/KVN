package com.github.kvn.desktopApp.vpn

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/**
 * The desktop analogue of the iOS App Group container: one per-user
 * directory holding the files the app writes for the engine and the engine
 * writes for the app. File names match the iOS channel table so the two
 * integrations read alike.
 */
class DesktopPaths(
    val root: Path,
) {
    val configYaml: Path get() = Path(root, CONFIG_YAML)
    val dnsServers: Path get() = Path(root, DNS_SERVERS)
    val logDir: Path get() = root

    fun ensureExists(): DesktopPaths {
        SystemFileSystem.createDirectories(root, mustCreate = false)
        restrictToOwner(root, isDirectory = true)
        return this
    }

    companion object {
        const val CONFIG_YAML = "config.yaml"
        const val DNS_SERVERS = "dns-servers.txt"

        fun forCurrentUser(): DesktopPaths =
            DesktopPaths(
                resolveRoot(
                    osName = System.getProperty("os.name").orEmpty(),
                    home = System.getProperty("user.home").orEmpty(),
                    env = System::getenv,
                ),
            )

        /** Pure so the per-OS rule is testable without faking the JVM. */
        fun resolveRoot(
            osName: String,
            home: String,
            env: (String) -> String?,
        ): Path =
            when {
                osName.startsWith("Mac") -> Path(home, "Library", "Application Support", "KVN")
                osName.startsWith("Windows") ->
                    Path(validEnvPath(env("APPDATA"), ::isWindowsAbsolute) ?: home, "KVN")
                else ->
                    validEnvPath(env("XDG_CONFIG_HOME"), ::isPosixAbsolute)?.let { Path(it, "kvn") }
                        ?: Path(home, ".config", "kvn")
            }

        /**
         * Rejects a blank or relative environment variable value rather than
         * passing it through. The XDG spec says a blank `XDG_CONFIG_HOME`
         * must be treated as unset, and some shells do export it that way;
         * `Path("", "kvn")` would otherwise yield the relative path `"kvn"`,
         * rooting `config.yaml` and the log in whatever the process's
         * working directory happens to be.
         *
         * [isAbsolute] is passed in rather than using `Path(value).isAbsolute`
         * because that delegates to the *host* JVM's filesystem semantics —
         * on a Unix build machine it says a `C:\...` value isn't absolute,
         * which is wrong for a value meant to describe a Windows path, and
         * would make [resolveRoot]'s Windows branch untestable off Windows.
         * [isWindowsAbsolute] and [isPosixAbsolute] judge by the target OS
         * this branch is for, not the one the test happens to run on.
         */
        private fun validEnvPath(
            value: String?,
            isAbsolute: (String) -> Boolean,
        ): String? = value?.takeIf { it.isNotBlank() && isAbsolute(it) }

        private fun isPosixAbsolute(value: String): Boolean = value.startsWith("/")

        private fun isWindowsAbsolute(value: String): Boolean =
            value.startsWith("\\\\") || Regex("^[A-Za-z]:[\\\\/].*").matches(value)
    }
}
