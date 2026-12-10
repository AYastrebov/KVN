package com.github.kvn.gradle

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The settings and the environment of building shoes from source. */
class ShoesSourceTest {
    private val sep = File.pathSeparator

    @Test
    fun aSettingIsReadOffLocalPropertiesAsAndroidStudioWritesThem() {
        val text =
            """
            ## This file must *NOT* be checked into Version Control Systems,
            sdk.dir=/Users/me/Library/Android/sdk
            kvn.shoes.build = true
            kvn.shoes.source=C\:\\shoes
            """.trimIndent()
        assertEquals("true", localProperty(text, BUILD_SHOES_PROPERTY))
        assertEquals("/Users/me/Library/Android/sdk", localProperty(text, "sdk.dir"))
        assertEquals("C:\\shoes", localProperty(text, SHOES_SOURCE_PROPERTY))
        assertNull(localProperty(text, SHOES_TOOLCHAIN_PROPERTY))
    }

    @Test
    fun theSourceOfAReleaseIsItsTagOnTheKvnBranch() {
        assertEquals("kvn-0.10.4", shoesSourceTag("0.10.4"))
        assertEquals("kvn-0.10.4", shoesSourceTag("v0.10.4"))
    }

    @Test
    fun rustupsDirectoriesComeFirstAndHomebrewsLast() {
        val home = File("/Users/me")
        val path = shoesBuildPath(home, "/usr/bin$sep/bin", exists = { true })
        assertEquals(
            listOf(
                "/Users/me/.cargo/bin",
                "/opt/homebrew/opt/rustup/bin",
                "/usr/bin",
                "/bin",
                "/opt/homebrew/bin",
                "/usr/local/bin",
            ),
            path.split(sep).map { it.replace('\\', '/') },
        )
    }

    @Test
    fun aDirectoryThatIsNotThereOrIsAlreadyOnThePathIsNotAdded() {
        val home = File("/Users/me")
        val path =
            shoesBuildPath(
                home,
                "/usr/local/bin$sep/usr/bin",
                exists = { it.path.replace('\\', '/').endsWith(".cargo/bin") },
            )
        assertEquals(
            listOf("/Users/me/.cargo/bin", "/usr/local/bin", "/usr/bin"),
            path.split(sep).map {
                it.replace('\\', '/')
            },
        )
    }

    @Test
    fun noInheritedPathStillFindsCargo() {
        assertEquals(
            "/Users/me/.cargo/bin",
            shoesBuildPath(File("/Users/me"), null, exists = {
                it.path.endsWith("cargo/bin")
            }),
        )
    }
}
