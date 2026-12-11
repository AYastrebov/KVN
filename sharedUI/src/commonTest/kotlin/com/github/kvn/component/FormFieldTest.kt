package com.github.kvn.component

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Runs on iosSimulatorArm64 and desktopTest only; see the `Test` filter in build.gradle.kts.
 *
 * The toggle is found by a content description containing the field's label,
 * which every language's string carries, so the test does not depend on the
 * machine's locale.
 */
@OptIn(ExperimentalTestApi::class)
class FormFieldTest {
    private val isPassword = SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)

    /** The text as drawn, after the visual transformation: dots while masked. */
    private fun ComposeUiTest.drawnText(): String {
        val node = onNode(hasSetTextAction()).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        val getLayout = requireNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action)
        val _ = getLayout(layouts)
        val drawn = layouts.first().layoutInput
        return drawn.text.text
    }

    @Test
    fun aSecretFieldStartsMaskedAndTheEyeRevealsAndHidesIt() =
        runComposeUiTest {
            setContent {
                FormField(value = "hunter2", onValueChange = {}, label = "Password", secret = true)
            }

            val masked = "\u2022".repeat("hunter2".length)
            assertEquals(masked, drawnText())
            onNode(hasContentDescription("Password", substring = true)).performClick()
            assertEquals("hunter2", drawnText())
            // Still a password field while shown: the keyboard must not learn it.
            onNode(hasSetTextAction()).assert(isPassword)
            onNode(hasContentDescription("Password", substring = true)).performClick()
            assertEquals(masked, drawnText())
        }

    @Test
    fun aPlainFieldHasNoEye() =
        runComposeUiTest {
            setContent {
                FormField(value = "example.com", onValueChange = {}, label = "Server", secret = false)
            }

            onNode(hasSetTextAction()).assert(!isPassword)
            onNode(hasContentDescription("Server", substring = true)).assertDoesNotExist()
        }
}
