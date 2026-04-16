package com.github.kray.gradle

import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property

abstract class ShoesBinaryExtension {

    /**
     * Path to the shoes source directory.
     *
     * Set this to skip cloning and use a local checkout instead:
     * ```
     * shoesBinary {
     *     shoesDir.set(file("../shoes"))
     * }
     * ```
     * If not set, shoes will be cloned from GitHub to `.shoes-src/`.
     */
    abstract val shoesDir: DirectoryProperty

    /** Git ref to use when cloning shoes (only used if [shoesDir] is not set). */
    abstract val shoesVersion: Property<String>

    init {
        shoesVersion.convention("main")
    }
}
