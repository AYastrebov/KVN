package com.github.kvn.androidApp

import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pin tests for the release build's R8 keep rules, for the reasons in `docs/architecture/android.md`, "R8":
 * shoes resolves its callback methods by name from Rust, so every class the AAR ships must stay whole, members
 * included, and Firebase's component discovery instantiates ML Kit's registrars by reflection, so their
 * constructors must survive. R8 runs in no unit test and in no debug build, so the rules are read as source here
 * and proven on a device.
 */
class ReleaseKeepRulesTest {
    @Test
    fun `the release rules keep every shoes class whole`() {
        assertRuleLine(KEEP_SHOES)
    }

    @Test
    fun `the release rules keep the constructors of the component registrars`() {
        assertRuleLine(KEEP_REGISTRARS)
    }

    private fun assertRuleLine(rule: String) {
        val rules = File("proguard-rules.pro").readLines()
        assertTrue(rule in rules, "proguard-rules.pro lacks the line `$rule`")
    }

    @Test
    fun `every class the shoes AAR ships is under the kept package`() {
        val classes = shoesAarClasses()
        assertTrue(classes.isNotEmpty(), "no classes read from the shoes AAR")
        val outside = classes.filterNot { it.startsWith("com.shoesproxy.") }
        assertEquals(emptyList(), outside, "classes outside the kept package")
    }

    /** The binary names of every class in the AAR's `classes.jar`; `:downloadShoesAndroid` puts the AAR in `libs/`. */
    private fun shoesAarClasses(): List<String> =
        ZipFile("libs/shoes-release.aar").use { aar ->
            ZipInputStream(aar.getInputStream(aar.getEntry("classes.jar"))).use { jar ->
                generateSequence { jar.nextEntry }
                    .map { it.name }
                    .filter { it.endsWith(".class") }
                    .map { it.removeSuffix(".class").replace('/', '.') }
                    .toList()
            }
        }

    private companion object {
        /** `{ *; }` is what keeps the callback methods, not only the class names. */
        const val KEEP_SHOES = "-keep class com.shoesproxy.** { *; }"

        /** The line newer firebase-components releases ship; `{ void <init>(); }` is what the old one lacks. */
        const val KEEP_REGISTRARS =
            "-keep class * implements com.google.firebase.components.ComponentRegistrar { void <init>(); }"
    }
}
