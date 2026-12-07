package com.github.kvn.component

import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.XhttpTransport
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val UUID = "b0e80a62-8a51-47f0-91f1-f0f7faf8d9d4"
private const val ENCRYPTION = "mlkem768x25519plus.native.0rtt.AAAA"
private const val SUDOKU = """{"tcp":[{"type":"sudoku","settings":{"password":"a&b=c#d+e%f"}}]}"""
private val MLDSA65 = "A".repeat(2603)

class VlessFormModelTest {
    private val input =
        FormInput(
            protocol = FormProtocol.VLESS,
            host = "example.com",
            port = 443,
            name = "S",
            uuid = UUID,
            vlessSecurity = VlessSecurity.TLS,
            vision = false,
        )

    private val xhttp = input.copy(vlessTransport = VlessTransport.XHTTP)

    private fun FormInput.saved(): VlessConfig = assertIs<VlessConfig>(parseShareLink(toShareLink()))

    /** Opening [link] in the form and saving it unchanged gives the same server. */
    private fun assertSurvivesEditing(link: String) {
        val config = assertIs<VlessConfig>(parseShareLink(link))
        val edited = ConfigFormState(FormProtocol.VLESS, config, config.tag.orEmpty()).toInput()
        assertTrue(edited.isComplete())
        assertEquals(config, edited.saved())
    }

    @Test
    fun xhttpOverTlsSurvivesEditing() {
        assertSurvivesEditing(
            "vless://$UUID@example.com:443?security=tls&sni=sni.example.com&alpn=h3&type=xhttp" +
                "&path=%2Fa%2Fb%3Fed%3D1&host=cdn.example.com&mode=packet-up" +
                "&extra=%7B%22xPaddingBytes%22%3A%22100-200%22%2C%22headers%22%3A%7B%22X-A%22%3A%22b%26c%22%7D%7D#S",
        )
    }

    @Test
    fun xhttpOverRealityWithMldsa65SurvivesEditing() {
        assertSurvivesEditing(
            "vless://$UUID@example.com:443?security=reality&pbk=key&sid=01&sni=sni.example.com" +
                "&pqv=$MLDSA65&type=xhttp&path=%2Fa#S",
        )
    }

    @Test
    fun encryptionWithVisionSurvivesEditing() {
        assertSurvivesEditing("vless://$UUID@example.com:443?encryption=$ENCRYPTION&flow=xtls-rprx-vision#S")
        assertSurvivesEditing(
            "vless://$UUID@example.com:443?encryption=$ENCRYPTION&flow=xtls-rprx-vision&type=xhttp#S",
        )
    }

    @Test
    fun sudokuSurvivesEditing() {
        val saved = input.copy(finalMask = SUDOKU).saved()
        assertEquals("a&b=c#d+e%f", saved.sudokuMasks.single().password)
        assertSurvivesEditing(input.copy(finalMask = SUDOKU).toShareLink())
    }

    @Test
    fun editingAServerWithoutVisionDoesNotTurnItOn() {
        assertSurvivesEditing("vless://$UUID@example.com:443?security=tls#S")
        assertTrue(ConfigFormState(FormProtocol.VLESS, null, "").vision)
    }

    @Test
    fun jsonPastedOverSeveralLinesStaysOneLink() {
        val link = input.copy(finalMask = "{\n  \"tcp\": [\r\n\t{\"type\": \"sudoku\"}\n]}").toShareLink()
        assertFalse(link.contains('\n') || link.contains('\r'))
        assertEquals(1, assertIs<VlessConfig>(parseShareLink(link)).sudokuMasks.size)
    }

    @Test
    fun visionIsWrittenOnlyWhereItMeansSomething() {
        assertEquals(VlessConfig.VISION_FLOW, input.copy(vision = true).saved().flow)
        assertNull(xhttp.copy(vision = true).saved().flow)
        assertNull(input.copy(vision = true, vlessSecurity = VlessSecurity.NONE).saved().flow)
        assertEquals(
            VlessConfig.VISION_FLOW,
            xhttp.copy(vision = true, vlessEncryption = ENCRYPTION).saved().flow,
        )
    }

    @Test
    fun xhttpValuesLeftFromBeforeSwitchingToTcpAreNotSaved() {
        val saved =
            input
                .copy(xhttpPath = "/a", xhttpMode = XhttpTransport.Mode.STREAM_UP, xhttpExtra = "broken", alpn = "h3")
                .also { assertTrue(it.isComplete()) }
                .saved()
        assertNull(saved.xhttp)
        assertNull(saved.alpn)
    }

    @Test
    fun noEncryptionMayBeSpelledOut() {
        val none = input.copy(vlessEncryption = "none")
        assertTrue(none.isComplete())
        assertNull(none.saved().encryption)
    }

    @Test
    fun theFieldTheEngineWouldRefuseIsMarkedAndHoldsSave() {
        fun assertMarked(
            field: VlessField,
            wrong: FormInput,
        ) {
            assertEquals(setOf(field), wrong.vlessInvalidFields())
            assertFalse(wrong.isComplete())
        }
        val reality =
            input.copy(vlessSecurity = VlessSecurity.REALITY, realityPublicKey = "key", realityShortId = "01")
        assertTrue(reality.isComplete())
        assertMarked(VlessField.ENCRYPTION, input.copy(vlessEncryption = "aes"))
        assertMarked(VlessField.MLDSA65, reality.copy(realityMldsa65 = "short"))
        assertMarked(VlessField.XHTTP_EXTRA, xhttp.copy(xhttpExtra = "{"))
        assertMarked(VlessField.XHTTP_EXTRA, xhttp.copy(xhttpExtra = """{"downloadSettings":{"address":"a"}}"""))
        assertMarked(VlessField.FINAL_MASK, input.copy(finalMask = """{"tcp":[{"type":"header-custom"}]}"""))
    }
}
