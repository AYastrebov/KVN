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
                osName.startsWith("Windows") -> Path(env("APPDATA") ?: home, "KVN")
                else -> env("XDG_CONFIG_HOME")?.let { Path(it, "kvn") } ?: Path(home, ".config", "kvn")
            }
    }
}
