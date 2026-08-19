package com.github.kvn.gradle

import org.gradle.api.provider.Property

abstract class ShoesBinaryExtension {
    /** GitHub repository the release artifacts are downloaded from. */
    abstract val repo: Property<String>

    /**
     * shoes release version, without the leading `v`.
     *
     * Defaults to the `shoes` entry in `gradle/libs.versions.toml`. Override
     * to try a different release without touching the catalog:
     * ```
     * shoesBinary {
     *     shoesVersion.set("0.3.0")
     * }
     * ```
     */
    abstract val shoesVersion: Property<String>

    init {
        repo.convention("AYastrebov/shoes")
    }
}
