package com.github.kvn.component

import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test

/** Runs on iosSimulatorArm64 and desktopTest only; see the `Test` filter in build.gradle.kts. */
@OptIn(ExperimentalTestApi::class)
class FormSectionTest {
    @Test
    fun collapsedContentIsHiddenUntilTheHeaderIsTapped() =
        runComposeUiTest {
            setContent {
                FormSection(title = "AmneziaWG 3.1", initiallyExpanded = false) {
                    Text("Jc", modifier = Modifier.testTag("t_body"))
                }
            }

            onNodeWithTag("t_body").assertDoesNotExist()
            onNodeWithText("AmneziaWG 3.1").performClick()
            onNodeWithTag("t_body").assertExists()
        }

    @Test
    fun aSectionThatStartsExpandedShowsItsContent() =
        runComposeUiTest {
            setContent {
                FormSection(title = "AmneziaWG 2.0", initiallyExpanded = true) {
                    Text("Jc", modifier = Modifier.testTag("t_body"))
                }
            }

            onNodeWithTag("t_body").assertExists()
        }
}
