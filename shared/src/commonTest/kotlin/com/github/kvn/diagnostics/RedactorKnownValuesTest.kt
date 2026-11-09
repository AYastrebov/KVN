package com.github.kvn.diagnostics

import com.github.kvn.viewmodel.configOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What the redactor knows from the saved configs. */
class RedactorKnownValuesTest {
    @Test
    fun `every fixture is a config KVN reads`() {
        // A fixture that does not parse would be covered by the whole-link
        // rule alone, and the field-by-field tests below would prove nothing.
        tenConfigs.forEach { fixture ->
            assertNotNull(saved(listOf(fixture)).configs.single().configOrNull(), fixture.name)
        }
        assertEquals(10, tenConfigs.size)
    }

    @Test
    fun `no value of any of the ten config types survives`() {
        val redactor = Redactor(saved(tenConfigs))

        tenConfigs.forEach { fixture ->
            fixture.secrets.forEach { secret ->
                val redacted = redactor.redact(engineLine("value=$secret end"))

                assertFalse(redacted.contains(secret, ignoreCase = true), "${fixture.name}: $secret is in: $redacted")
                // Paired with what must stay, or an empty string would pass.
                assertTrue(redacted.startsWith(engineLine("value=<")), "${fixture.name}: lost the line: $redacted")
                assertTrue(redacted.endsWith("> end"), "${fixture.name}: lost the line: $redacted")
            }
        }
    }

    @Test
    fun `a share link is replaced as a whole`() {
        val redactor = Redactor(saved(tenConfigs))

        tenConfigs.forEach { fixture ->
            val redacted = redactor.redact(engineLine("importing ${fixture.link} failed"))

            // Nothing of the link is left over around its placeholder: not
            // the scheme, a query key or a line of a `.conf`.
            assertEquals(engineLine("importing <link-1> failed"), redacted, fixture.name)
        }
    }
}
