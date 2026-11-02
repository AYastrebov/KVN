package com.github.kvn.component

import com.github.kvn.engine.PhobosObfuscation
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fake keys and a documentation address; no real server. */
class WireGuardPhobosFormTest {
    private val input =
        WireGuardFormInput(
            name = "Phobos",
            serverAddress = "203.0.113.9",
            port = "51824",
            privateKey = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
            peerPublicKey = "AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=",
            tunnelAddress = "10.25.0.4/32",
            allowedIps = "0.0.0.0/0",
            mtu = "1420",
            phobosKey = "fake-preset-key",
            phobosMasking = PhobosObfuscation.Masking.MEDIA,
            phobosMaxDummy = "40",
            phobosObfuscateBytes = "16",
            phobosMediaSsrc = "305419896",
        )

    @Test
    fun `a Phobos key saves WireGuard behind the obfuscation and opens again unchanged`() {
        assertTrue(input.validate().isEmpty(), input.validate().toString())
        val saved = assertIs<WireGuardConfig>(parseShareLink(input.toConfText()))
        val phobos = assertNotNull(saved.phobos)
        assertEquals("fake-preset-key", phobos.key)
        assertEquals(PhobosObfuscation.Masking.MEDIA, phobos.masking)
        assertEquals(40, phobos.maxDummy)
        assertEquals(16L, phobos.obfuscateBytes)
        assertEquals(305419896L, phobos.mediaSsrc)
        assertEquals("203.0.113.9", saved.host)
        assertEquals(input.copy(name = ""), saved.toWireGuardInput())
    }

    @Test
    fun `without a key the form saves plain WireGuard`() {
        val plain =
            input.copy(
                phobosKey = "",
                phobosMasking = PhobosObfuscation.Masking.AUTO,
                phobosMaxDummy = "",
                phobosObfuscateBytes = "",
                phobosMediaSsrc = "",
            )
        assertTrue(plain.validate().isEmpty())
        assertNull(assertIs<WireGuardConfig>(parseShareLink(plain.toConfText())).phobos)
        assertFalse(plain.hasPhobos())
    }

    @Test
    fun `other Phobos values without the key are an error at the key`() {
        assertNotNull(input.copy(phobosKey = "").validate()[WgField.PHOBOS_KEY])
    }

    @Test
    fun `Phobos with AmneziaWG values is an error at the key`() {
        assertNotNull(input.copy(jc = "4").validate()[WgField.PHOBOS_KEY])
        assertNotNull(input.copy(randomTrailers = true).validate()[WgField.PHOBOS_KEY])
    }

    @Test
    fun `values outside the reference ranges are errors at their fields`() {
        val errors = input.copy(phobosMaxDummy = "1025", phobosMediaPt = "128", phobosMediaClock = "1001").validate()
        assertNotNull(errors[WgField.PHOBOS_MAX_DUMMY])
        assertNotNull(errors[WgField.PHOBOS_MEDIA_PT])
        assertNotNull(errors[WgField.PHOBOS_MEDIA_CLOCK])
    }

    @Test
    fun `RTP values hidden by another masking are not saved`() {
        val stun = input.copy(phobosMasking = PhobosObfuscation.Masking.STUN, mtu = "1280")
        val saved = assertIs<WireGuardConfig>(parseShareLink(stun.toConfText()))
        assertNull(saved.phobos?.mediaSsrc)
    }

    @Test
    fun `the fragmentation hint counts the Phobos frame`() {
        // 1420 + 60 + 12 fits a 1500-byte path under RTP; STUN's 24 does not.
        assertNull(input.fragmentationHint())
        val hint = assertNotNull(input.copy(phobosMasking = PhobosObfuscation.Masking.STUN).fragmentationHint())
        assertTrue("1416" in hint, hint)
    }
}
