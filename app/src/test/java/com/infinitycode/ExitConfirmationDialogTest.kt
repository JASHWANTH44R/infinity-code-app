package com.infinitycode

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.infinitycode.ui.theme.InfinityCodeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExitConfirmationDialogTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun unsavedChanges_warnAndRequireExplicitDiscard() {
        var confirmed = false
        var cancelled = false
        composeRule.setContent {
            InfinityCodeTheme {
                ExitConfirmationDialog(
                    reasons = listOf(
                        "You have 2 unsaved editor files. Those changes will be lost.",
                        "An AI response is still streaming. It will be stopped.",
                    ),
                    onCancel = { cancelled = true },
                    onConfirm = { confirmed = true },
                )
            }
        }

        composeRule.onNodeWithTag("exit_confirmation_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Exit Infinity Code?").assertIsDisplayed()
        composeRule.onNodeWithText("2 unsaved editor files", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Discard & exit").assertIsDisplayed()

        composeRule.onNodeWithTag("exit_cancel_button").performClick()
        assertTrue(cancelled)
        assertTrue(!confirmed)

        composeRule.onNodeWithTag("exit_confirm_button").performClick()
        assertTrue(confirmed)
    }

    @Test
    fun streamingOnly_usesExitAnywayLabel() {
        composeRule.setContent {
            InfinityCodeTheme {
                ExitConfirmationDialog(
                    reasons = listOf("An AI response is still streaming. It will be stopped."),
                    onCancel = {},
                    onConfirm = {},
                )
            }
        }
        composeRule.onNodeWithText("Exit anyway").assertIsDisplayed()
    }
}