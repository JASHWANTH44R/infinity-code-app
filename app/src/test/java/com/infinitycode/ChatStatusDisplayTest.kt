package com.infinitycode

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.infinitycode.model.ChatStatusLabels
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.ReasoningVariantLabels
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatScreenUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatStatusDisplayTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun waitingStatus_andReasoningVariants_neverExposeInternalOrPlaceholderValues() {
        assertEquals("Waiting for a response…", ChatStatusLabels.WAITING_FOR_RESPONSE)
        assertFalse(ChatStatusLabels.WAITING_FOR_RESPONSE.any { it.isDigit() })
        assertFalse(ChatStatusLabels.WAITING_FOR_RESPONSE.contains("fd3af24c"))

        assertNull(ReasoningVariantLabels.sanitize("# ok"))
        assertFalse(ReasoningVariantLabels.isValid("# ok"))
        assertEquals("Default", ReasoningVariantLabels.label("# ok"))
        assertEquals("High", ReasoningVariantLabels.label("high"))
        assertEquals("Xhigh", ReasoningVariantLabels.label("xhigh"))
        assertTrue(ReasoningVariantLabels.isValid("medium"))
    }

    @Test
    fun composerThinkingChip_ignoresInvalidPlaceholderVariant() {
        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        linuxInstalled = true,
                        setupComplete = true,
                    ),
                    runtimeHealth = RuntimeHealthState(
                        isServiceRunning = true,
                        isServerAlive = true,
                        lifecyclePhase = OpenCodeLifecyclePhase.READY,
                    ),
                    chatState = ChatScreenUiState(
                        activeModelDisplayLabel = "OpenCode · Test Model",
                        activeModelName = "Test Model",
                        activeModelVariants = listOf("low", "# ok", "high"),
                        activeModelSupportsReasoning = true,
                        selectedReasoningVariant = "# ok",
                    ),
                    providers = emptyList(),
                    onComposerChange = {},
                    onVoiceResult = {},
                    onAttachFile = {},
                    onRemoveAttachment = {},
                    onSetProjectTag = {},
                    onSelectProvider = {},
                    onOpenProviderSetup = {},
                    onStartOpenCodeServer = {},
                    onSend = {},
                    onStop = {},
                    onRetry = {},
                    onRegenerate = {},
                    onContinueInNewSession = {},
                )
            }
        }
        composeRule.onNodeWithTag("composer_thinking_chip").assertIsDisplayed()
        composeRule.onNodeWithText("Thinking: Default").assertIsDisplayed()
        composeRule.onNodeWithText("# ok", substring = true).assertDoesNotExist()
    }
}
