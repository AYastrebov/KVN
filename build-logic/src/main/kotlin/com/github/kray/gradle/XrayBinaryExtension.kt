package com.github.kray.gradle

import org.gradle.api.provider.Property

abstract class XrayBinaryExtension {
    /** Git ref for libXray (Android AAR + iOS XCFramework). */
    abstract val libXrayVersion: Property<String>
    /** Git ref for Xray-core (Desktop binary). */
    abstract val xrayCoreVersion: Property<String>

    init {
        libXrayVersion.convention("main")
        xrayCoreVersion.convention("main")
    }
}
