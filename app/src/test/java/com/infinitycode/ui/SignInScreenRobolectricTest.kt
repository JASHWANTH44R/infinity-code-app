package com.infinitycode.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.infinitycode.auth.AuthError
import com.infinitycode.auth.AuthUiState
import com.infinitycode.ui.screens.SignInScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SignInScreenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun signInScreen_showsButtonAndNoErrorInitially() {
        composeRule.setContent {
            InfinityCodeTheme {
                SignInScreen(
                    authState = AuthUiState.SignedOut(),
                    onSignInClick = {},
                    onSignedIn = {},
                )
            }
        }
        composeRule.onNodeWithTag("signin_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("signin_button").assertIsEnabled()
        composeRule.onNodeWithTag("signin_error_card").assertDoesNotExist()
    }

    @Test
    fun signInScreen_showsErrorCardWithRetryForNoAccount() {
        var clicks = 0
        composeRule.setContent {
            InfinityCodeTheme {
                SignInScreen(
                    authState = AuthUiState.SignedOut(AuthError.NO_GOOGLE_ACCOUNT),
                    onSignInClick = { clicks++ },
                    onSignedIn = {},
                )
            }
        }
        composeRule.onNodeWithTag("signin_error_card").assertIsDisplayed()
        composeRule.onNodeWithTag("signin_button").assertIsEnabled()
        composeRule.onNodeWithTag("signin_button").performClick()
        assertTrue(clicks == 1)
    }

    @Test
    fun signInScreen_disablesButtonWhileSigningIn() {
        composeRule.setContent {
            InfinityCodeTheme {
                SignInScreen(
                    authState = AuthUiState.SigningIn,
                    onSignInClick = {},
                    onSignedIn = {},
                )
            }
        }
        composeRule.onNodeWithTag("signin_button").assertIsNotEnabled()
    }
}
