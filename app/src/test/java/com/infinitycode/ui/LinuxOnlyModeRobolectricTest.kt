package com.infinitycode.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.screens.SettingsAboutScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.SettingsUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 32-bit ARM devices have Linux but no OpenCode agent. They now get direct AI chat mode
 * (Infinity Models / OpenAI-compatible BYOK) instead of a dead-end screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinuxOnlyModeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun homeChatScreen_32bitShowsDirectChatBannerAndComposerAndTerminalButton() {
        var openedTerminal = false
        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        linuxInstalled = true,
                        linuxPrettyName = "Ubuntu 24.04.5 LTS",
                        setupComplete = true,
                        selectedDistro = LinuxDistro.UBUNTU_24_04,
                    ),
                    runtimeHealth = RuntimeHealthState(),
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
                    openCodeSupported = false,
                    onOpenTerminal = { openedTerminal = true },
                )
            }
        }
        composeRule.onNodeWithTag("direct_chat_mode_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("direct_chat_open_terminal_button").performClick()
        assertTrue(openedTerminal)
        composeRule.onNodeWithTag("composer_card").assertIsDisplayed()
        composeRule.onNodeWithTag("home_status_line").assertDoesNotExist()
        composeRule.onNodeWithTag("home_linux_only_title").assertDoesNotExist()
    }

    @Test
    fun settingsScreen_linuxOnlyHidesOpenCodeRowsAndKeepsLinuxEnvironment() {
        composeRule.setContent {
            InfinityCodeTheme {
                SettingsAboutScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        linuxInstalled = true,
                        linuxPrettyName = "Ubuntu 24.04.5 LTS",
                        selectedDistro = LinuxDistro.UBUNTU_24_04,
                    ),
                    sessionState = InstallSessionUiState(),
                    settingsState = SettingsUiState(),
                    providers = emptyList(),
                    onRefreshStorage = {},
                    onSetThemeMode = {},
                    onSetEditorFontSize = {},
                    onSetTerminalFontSize = {},
                    onSetHapticsEnabled = {},
                    onSetNotificationsEnabled = {},
                    onClearCache = {},
                    onBuildRedactedLogExport = { "" },
                    onClearAppData = {},
                    onDismissBanner = {},
                    onOpenOpenCodeManager = {},
                    onOpenProviderSetup = {},
                    onOpenModelSettings = {},
                    onOpenMcpManager = {},
                    onOpenPluginManager = {},
                    onOpenGitClient = {},
                    onOpenLinuxEnvironment = {},
                    onOpenFileManager = {},
                    onOpenCodeEditor = {},
                    onOpenChatHistory = {},
                    onOpenDiagnostics = {},
                    openCodeSupported = false,
                )
            }
        }
        composeRule.onNodeWithTag("settings_linux_only_note").assertExists()
        composeRule.onNodeWithTag("settings_opencode_manager_button").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_model_settings_button").assertExists()
        composeRule.onNodeWithTag("settings_mcp_servers_button").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_rea_button").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_plugin_manager_button").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_chat_history_button").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_timeout_0").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_linux_env_button").assertExists()
    }
}
