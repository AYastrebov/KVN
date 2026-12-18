package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KvnVersionTest {
    @Test
    fun aTaggedCommitIsARelease() {
        val v = kvnVersionOf("0.4.0", "366\n", "933d06d\n", "v0.4.0\n")

        assertTrue(v.release)
        assertEquals("0.4.0", v.name)
        assertEquals("0.4.0 (385)", v.label)
    }

    @Test
    fun anythingElseIsADevBuildThatNamesItsCommit() {
        val v = kvnVersionOf("0.4.0", "371", "a1b2c3d", "some-other-tag\nv0.3.0")

        assertFalse(v.release)
        assertEquals("0.4.0-dev+a1b2c3d", v.name)
        assertEquals("0.4.0-dev+a1b2c3d (390)", v.label)
    }

    @Test
    fun withoutGitTheBuildIsADevBuildNumberedOne() {
        val v = kvnVersionOf("0.4.0", "", "", "")

        assertEquals(1, v.build)
        assertEquals("0.4.0-dev+unknown (1)", v.label)
    }

    /** v0.4.0 shipped as 467, and the rewritten history counts 448 commits up to it. */
    @Test
    fun theCommitsTheHistoryRewriteDroppedStillCount() {
        assertEquals(467, kvnVersionOf("0.4.0", "448", "ea05725", "v0.4.0").build)
        assertEquals(468, kvnVersionOf("0.4.0", "449", "x", "").build)
    }

    @Test
    fun theMsiCarriesTheBuildAsItsThirdField() {
        assertEquals("0.4.385", kvnVersionOf("0.4.0", "366", "x", "").msiVersion)
    }

    @Test
    fun theMsiRefusesABuildPastItsLimit() {
        assertFailsWith<IllegalStateException> { kvnVersionOf("0.4.0", "65517", "x", "").msiVersion }
    }

    @Test
    fun macOsCarriesAnAlphaVersionWithAFirstNumberOfOne() {
        assertEquals("1.4.0", kvnVersionOf("0.4.0", "366", "x", "").macVersion)
        assertEquals("1.12.3", kvnVersionOf("0.12.3", "366", "x", "").macVersion)
    }

    @Test
    fun macOsCarriesAVersionPastAlphaUnchanged() {
        assertEquals("1.0.0", kvnVersionOf("1.0.0", "366", "x", "").macVersion)
        assertEquals("2.3.4", kvnVersionOf("2.3.4", "366", "x", "").macVersion)
    }

    @Test
    fun theVersionIsNumbersOnly() {
        listOf("0.4", "0.4.0-alpha", "v0.4.0", "0.04.0", "256.0.0", "0.256.0").forEach {
            assertFailsWith<IllegalArgumentException>(it) { requireNumericVersion(it) }
        }
        requireNumericVersion("0.4.0")
        requireNumericVersion("255.255.9999")
    }

    @Test
    fun theXcconfigCarriesBothAppleKeys() {
        val text = iosVersionXcconfig(kvnVersionOf("0.4.0", "366", "x", ""))

        assertTrue("MARKETING_VERSION = 0.4.0" in text.lines(), text)
        assertTrue("CURRENT_PROJECT_VERSION = 385" in text.lines(), text)
    }
}
