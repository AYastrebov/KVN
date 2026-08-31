package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class PercentEncodeTest {
    @Test
    fun everyStructureBreakingCharacterRoundTrips() {
        val hostile = "p@ss:w%rd#1+x/y z?&="

        assertEquals(hostile, percentDecode(percentEncode(hostile)))
    }

    @Test
    fun encodedOutputContainsNoRawReservedCharacters() {
        val encoded = percentEncode("p@ss:w#rd")

        assertEquals("p%40ss%3Aw%23rd", encoded)
    }

    @Test
    fun nonAsciiPassesThroughVerbatimAndStillRoundTrips() {
        // percentDecode is byte-naive: encoding UTF-8 %XX sequences would NOT
        // round-trip through it. Passing non-ASCII through raw does.
        assertEquals("пароль", percentEncode("пароль"))
        assertEquals("пароль", percentDecode(percentEncode("пароль")))
    }

    @Test
    fun ordinaryCredentialsAreUntouched() {
        assertEquals("s3cret-Pass_word.123~", percentEncode("s3cret-Pass_word.123~"))
    }
}
