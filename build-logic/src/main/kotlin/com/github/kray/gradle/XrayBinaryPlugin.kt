package com.github.kray.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Registers tasks for building Xray native binaries from source.
 *
 * Apply this plugin to the **root** project. It registers:
 * - `buildXrayAndroid`  → androidApp/libs/libXray.aar
 * - `buildXrayIos`      → iosApp/PacketTunnel/LibXray.xcframework
 * - `buildXrayDesktop`  → desktopApp/resources/xray + geo data
 * - `buildXrayAll`      → all of the above
 *
 * Configure via the `xrayBinary` extension:
 * ```
 * xrayBinary {
 *     libXrayVersion.set("v26.1.23")
 *     xrayCoreVersion.set("v1.260327.0")
 * }
 * ```
 */
class XrayBinaryPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val ext = project.extensions.create("xrayBinary", XrayBinaryExtension::class.java)
        val rootDir = project.rootDir

        val libXraySrcDir = rootDir.resolve(".libxray-src")
        val xrayCoreSrcDir = rootDir.resolve(".xray-core-src")

        // --- Clone / update repos ---

        val cloneLibXray = project.tasks.register("cloneLibXray", GitCloneTask::class.java) {
            group = "xray"
            description = "Clone or update libXray source"
            repoUrl.set("https://github.com/XTLS/libXray.git")
            gitRef.set(ext.libXrayVersion)
            outputDir.set(libXraySrcDir)
        }

        val cloneXrayCore = project.tasks.register("cloneXrayCore", GitCloneTask::class.java) {
            group = "xray"
            description = "Clone or update Xray-core source"
            repoUrl.set("https://github.com/XTLS/Xray-core.git")
            gitRef.set(ext.xrayCoreVersion)
            outputDir.set(xrayCoreSrcDir)
        }

        // --- Platform builds ---

        val buildAndroid = project.tasks.register("buildXrayAndroid", BuildXrayAndroidTask::class.java) {
            group = "xray"
            description = "Build libXray AAR for Android → androidApp/libs/"
            libXrayDir.set(libXraySrcDir)
            outputDir.set(rootDir.resolve("androidApp/libs"))
            dependsOn(cloneLibXray)
        }

        val buildIos = project.tasks.register("buildXrayIos", BuildXrayIosTask::class.java) {
            group = "xray"
            description = "Build LibXray XCFramework for iOS → iosApp/PacketTunnel/"
            libXrayDir.set(libXraySrcDir)
            outputDir.set(rootDir.resolve("iosApp/PacketTunnel"))
            dependsOn(cloneLibXray)
        }

        val buildDesktop = project.tasks.register("buildXrayDesktop", BuildXrayDesktopTask::class.java) {
            group = "xray"
            description = "Build xray-core binary for Desktop → desktopApp/resources/"
            xrayCoreDir.set(xrayCoreSrcDir)
            outputDir.set(rootDir.resolve("desktopApp/resources"))
            dependsOn(cloneXrayCore)
        }

        project.tasks.register("buildXrayAll") {
            group = "xray"
            description = "Build all Xray native binaries (Android + iOS + Desktop)"
            dependsOn(buildAndroid, buildIos, buildDesktop)
        }
    }
}
