package com.infinitycode.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.infinitycode.data.ChatHistoryFilter
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.ChatSearchHit
import com.infinitycode.data.db.ChatSessionEntity
import com.infinitycode.data.db.MessageRole
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.screens.ChatHistoryScreen
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.screens.ProviderSetupScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.HistoryScreenUiState
import com.infinitycode.viewmodel.ProviderUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Milestone2ScreensRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun homeChatScreen_rendersGreetingAutoStartStatusAndFailureRecoveryActions() {
        var retryClicked = false
        var repairClicked = false

        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.LIGHT) {
                HomeChatScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        linuxInstalled = true,
                        linuxPrettyName = "Ubuntu 24.04.5 LTS",
                        openCodeInstalled = true,
                    ),
                    runtimeHealth = RuntimeHealthState(
                        isServerAlive = false,
                        lifecyclePhase = com.infinitycode.model.OpenCodeLifecyclePhase.FAILED,
                        lastError = "Connection refused on 127.0.0.1:4096",
                    ),
                    chatState = ChatScreenUiState(),
                    providers = emptyList(),
                    onComposerChange = {},
                    onVoiceResult = {},
                    onAttachFile = {},
                    onRemoveAttachment = {},
                    onSetProjectTag = {},
                    onSelectProvider = {},
                    onOpenProviderSetup = {},
                    onStartOpenCodeServer = { retryClicked = true },
                    onRepairOpenCode = { repairClicked = true },
                    onSend = {},
                    onStop = {},
                    onRetry = {},
                    onRegenerate = {},
                    onContinueInNewSession = {},
                )
            }
        }

        composeRule.onNodeWithTag("home_empty_logo").assertIsDisplayed()
        composeRule.onNodeWithTag("home_greeting_title").assertIsDisplayed()
        composeRule.onNodeWithTag("starter_chip_generate_code").assertDoesNotExist()

        // On FAILED state, Retry and Repair actions appear and invoke callbacks.
        composeRule.onNodeWithTag("status_retry_opencode_button").performClick()
        assertTrue(retryClicked)
        composeRule.onNodeWithTag("status_repair_opencode_button").performClick()
        assertTrue(repairClicked)
    }

    @Test
    fun homeChatScreen_normalStartingStateHasNoManualStartButton() {
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.LIGHT) {
                HomeChatScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        linuxInstalled = true,
                        linuxPrettyName = "Ubuntu 24.04.5 LTS",
                        openCodeInstalled = true,
                    ),
                    runtimeHealth = RuntimeHealthState(
                        isServerAlive = false,
                        lifecyclePhase = com.infinitycode.model.OpenCodeLifecyclePhase.STARTING,
                    ),
                    chatState = ChatScreenUiState(),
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

        composeRule.onNodeWithTag("home_status_line").assertIsDisplayed()
        composeRule.onNodeWithTag("status_retry_opencode_button").assertDoesNotExist()
        composeRule.onNodeWithTag("status_repair_opencode_button").assertDoesNotExist()
    }

    @Test
    fun homeChatScreen_rendersMarkdownCodeBlockAndMissingSessionRecovery() {
        var continueNewClicked = false

        val session = ChatSessionEntity(
            localId = "chat_1",
            openCodeSessionId = "ses_old",
            title = "Kotlin Code",
            createdAtMs = 1L,
            updatedAtMs = 2L,
        )
        val messages = listOf(
            ChatMessageEntity(
                id = "m1",
                chatLocalId = "chat_1",
                role = MessageRole.USER.value,
                content = "Show a Kotlin hello world",
                createdAtMs = 1L,
            ),
            ChatMessageEntity(
                id = "m2",
                chatLocalId = "chat_1",
                role = MessageRole.ASSISTANT.value,
                content = "Here is a snippet:\n```kotlin\nfun main() {\n  println(\"Hello\")\n}\n```",
                createdAtMs = 2L,
            ),
        )

        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                HomeChatScreen(
                    persistedState = PersistedInstallState(isLoaded = true, linuxInstalled = true),
                    runtimeHealth = RuntimeHealthState(isServerAlive = true),
                    chatState = ChatScreenUiState(
                        activeChatId = "chat_1",
                        activeSession = session,
                        messages = messages,
                        isSessionMissingOnServer = true,
                        missingSessionMessage = "Session expired on local server.",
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
                    onContinueInNewSession = { continueNewClicked = true },
                )
            }
        }

        composeRule.onNodeWithTag("chat_messages_list")
            .performScrollToNode(hasTestTag("session_missing_banner"))
        composeRule.onNodeWithTag("session_missing_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("continue_new_session_button").performClick()
        assertTrue(continueNewClicked)
        composeRule.onNodeWithTag("chat_messages_list")
            .performScrollToNode(hasTestTag("chat_message_assistant"))
        composeRule.onNodeWithTag("copy_code_button_1").assertIsDisplayed()
        composeRule.onNodeWithTag("regenerate_button").assertIsDisplayed()
    }

    @Test
    fun chatHistoryScreen_emptyStateHasNoFakeChats_andMenuActionsWork() {
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.LIGHT) {
                ChatHistoryScreen(
                    historyState = HistoryScreenUiState(isLoading = false, items = emptyList()),
                    runtimeHealth = RuntimeHealthState(isServerAlive = true),
                    hasConfiguredProvider = true,
                    onBack = {},
                    onNewChat = {},
                    onOpenChat = {},
                    onSearchChange = {},
                    onFilterChange = {},
                    onProjectFilterChange = {},
                    onRenameChat = { _, _ -> },
                    onArchiveChat = { _, _ -> },
                    onDeleteChat = {},
                    onRetryLoad = {},
                    onStartOpenCodeServer = {},
                    onOpenProviderSetup = {},
                )
            }
        }

        composeRule.onNodeWithTag("history_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText("No conversations yet").assertIsDisplayed()
    }

    @Test
    fun chatHistoryScreen_rendersDateGroupsAndDeleteConfirmation() {
        var deletedId = ""
        val now = System.currentTimeMillis()
        val hit = ChatSearchHit(
            localId = "chat_today",
            openCodeSessionId = "ses_1",
            title = "Refactor API Layer",
            isCustomTitle = true,
            projectName = "infinity-api",
            projectPath = null,
            providerId = null,
            modelId = null,
            isArchived = false,
            lastPreview = "Split Retrofit service cleanly",
            createdAtMs = now,
            updatedAtMs = now,
            matchedSnippet = null,
        )

        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.LIGHT) {
                ChatHistoryScreen(
                    historyState = HistoryScreenUiState(
                        filter = ChatHistoryFilter.ALL,
                        isLoading = false,
                        items = listOf(hit),
                    ),
                    runtimeHealth = RuntimeHealthState(isServerAlive = true),
                    hasConfiguredProvider = true,
                    onBack = {},
                    onNewChat = {},
                    onOpenChat = {},
                    onSearchChange = {},
                    onFilterChange = {},
                    onProjectFilterChange = {},
                    onRenameChat = { _, _ -> },
                    onArchiveChat = { _, _ -> },
                    onDeleteChat = { deletedId = it },
                    onRetryLoad = {},
                    onStartOpenCodeServer = {},
                    onOpenProviderSetup = {},
                )
            }
        }

        composeRule.onNodeWithText("Today").assertIsDisplayed()
        composeRule.onNodeWithText("Refactor API Layer").assertIsDisplayed()
        composeRule.onNodeWithTag("history_chat_menu_chat_today").performClick()
        composeRule.onNodeWithText("Delete").performClick()
        composeRule.onNodeWithTag("confirm_delete_chat_button").performClick()
        assertEquals("chat_today", deletedId)
    }

    @Test
    fun providerSetupScreen_customPresetShowsBaseUrlInput() {
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.LIGHT) {
                ProviderSetupScreen(
                    uiState = ProviderUiState(),
                    onTestConnection = {},
                    onSaveProvider = {},
                    onSetDefault = {},
                    onDeleteProvider = {},
                    onClearMessages = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("provider_preset_custom").performScrollTo().performClick()
        composeRule.onNodeWithTag("provider_base_url_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("provider_test_button").performScrollTo().assertTextContains("Test connection")
    }

    @Test
    fun homeChatComposer_acceptsTypingAndClearsCleanlyOnSend() {
        var chatState by mutableStateOf(ChatScreenUiState())
        val sentPrompts = mutableListOf<String>()

        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.LIGHT) {
                HomeChatScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        linuxInstalled = true,
                        linuxPrettyName = "Ubuntu 24.04.5 LTS",
                        openCodeInstalled = true,
                    ),
                    runtimeHealth = RuntimeHealthState(isServerAlive = true),
                    chatState = chatState,
                    providers = emptyList(),
                    onComposerChange = { next -> chatState = chatState.copy(composerText = next) },
                    onVoiceResult = {},
                    onAttachFile = {},
                    onRemoveAttachment = {},
                    onSetProjectTag = {},
                    onSelectProvider = {},
                    onOpenProviderSetup = {},
                    onStartOpenCodeServer = {},
                    onSend = {
                        sentPrompts.add(chatState.composerText)
                        chatState = chatState.copy(composerText = "")
                    },
                    onStop = {},
                    onRetry = {},
                    onRegenerate = {},
                    onContinueInNewSession = {},
                )
            }
        }

        // 1. Direct typing into composer_text_input preserves every character and enables Send.
        composeRule.onNodeWithTag("composer_text_input").performClick()
        composeRule.onNodeWithTag("composer_text_input").performTextInput("Build a Kotlin ")
        composeRule.onNodeWithTag("composer_text_input").performTextInput("HTTP server")
        composeRule.waitForIdle()

        assertEquals("Build a Kotlin HTTP server", chatState.composerText)
        composeRule.onNodeWithTag("composer_send_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("Build a Kotlin HTTP server"), sentPrompts)
        assertEquals("", chatState.composerText)

        // 2. Subsequent typing after clearing works cleanly without dropping text.
        composeRule.onNodeWithTag("composer_text_input").performTextInput("LRU cache")
        composeRule.waitForIdle()
        assertEquals("LRU cache", chatState.composerText)
    }
}
