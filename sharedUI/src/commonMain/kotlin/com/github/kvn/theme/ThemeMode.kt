package com.github.kvn.theme

/**
 * Which palette the app draws in.
 *
 * [System] is the default and follows the platform. The two overrides exist
 * because a phone set to follow the light/dark schedule is not the same thing
 * as a person who wants this app dark — a VPN client is often opened in the
 * dark for a moment and closed again.
 */
enum class ThemeMode {
    System,
    Light,
    Dark,
    ;

    companion object {
        /**
         * The mode stored under [name], or [System] for anything unrecognised —
         * an older snapshot, or one written by a build that knew a mode this one
         * does not.
         */
        fun fromNameOrDefault(name: String?): ThemeMode = entries.firstOrNull { it.name == name } ?: System
    }
}
