package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The snapshot, the Android intent and the view model all carry a choice as this pair. */
class DnsChoiceCodecTest {
    @Test
    fun `a preset round-trips by name with no JSON`() {
        val choice = DnsChoice.Preset(DnsProvider.Quad9)
        assertEquals("Quad9", choice.providerName())
        assertNull(choice.customJson())
        assertEquals(choice, decodeDnsChoice(choice.providerName(), choice.customJson()))
    }

    @Test
    fun `a custom resolver round-trips as the custom name plus JSON`() {
        val choice = DnsChoice.Custom(type = CustomDnsType.DOT, ip = "9.9.9.9", tlsName = "dns.quad9.net")
        assertEquals(DNS_CHOICE_CUSTOM_NAME, choice.providerName())
        assertEquals(choice, decodeDnsChoice(choice.providerName(), choice.customJson()))
    }

    @Test
    fun `anything unknown decodes to the default`() {
        assertEquals(DnsChoice.Default, decodeDnsChoice(null, null))
        assertEquals(DnsChoice.Default, decodeDnsChoice("NoSuchProvider", null))
        assertEquals(DnsChoice.Default, decodeDnsChoice(DNS_CHOICE_CUSTOM_NAME, "{not json"))
        assertEquals(DnsChoice.Default, decodeDnsChoice(DNS_CHOICE_CUSTOM_NAME, null))
    }
}
