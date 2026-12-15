package com.infinitycode

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.ui.screens.AboutScreen
import com.infinitycode.ui.screens.DEVELOPER_GITHUB_URL
import com.infinitycode.ui.screens.DEVELOPER_TELEGRAM_URL
import com.infinitycode.ui.screens.GITHUB_APP_PACKAGES
import com.infinitycode.ui.screens.MainWorkspaceShell
import com.infinitycode.ui.screens.TELEGRAM_APP_PACKAGES
import com.infinitycode.ui.screens.openExternalLinkPreferringApp
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.ModelCatalogUiState
import com.infinitycode.viewmodel.ProjectsUiState
import com.infinitycode.viewmodel.SettingsUiState
import com.infinitycode.viewmodel.TerminalUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AboutScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aboutScreen_displaysOnlyDeveloperInfoAndHandlesBackAndLinks() {
        var backClicked = false
        val openedLinks = mutableListOf<Pair<String, List<String>>>()

        composeRule.setContent {
            InfinityCodeTheme {
                AboutScreen(
                    onBack = { backClicked = true },
                    onOpenUrl = { url, pkgs -> openedLinks += url to pkgs },
                )
            }
        }

        composeRule.onNodeWithText("About").assertIsDisplayed()
        composeRule.onNodeWithTag("about_developer_name").assertIsDisplayed()
        composeRule.onNodeWithText("Jashwanth Arepally").assertIsDisplayed()
        composeRule.onNodeWithTag("about_developer_title").assertIsDisplayed()
        composeRule.onNodeWithText("Android & Software Developer").assertIsDisplayed()

        composeRule.onNodeWithTag("about_github_button").assertIsDisplayed()
        composeRule.onNodeWithText("GitHub").assertIsDisplayed()
        composeRule.onNodeWithText(DEVELOPER_GITHUB_URL).assertIsDisplayed()

        composeRule.onNodeWithTag("about_telegram_button").assertIsDisplayed()
        composeRule.onNodeWithText("Telegram").assertIsDisplayed()
        composeRule.onNodeWithText(DEVELOPER_TELEGRAM_URL).assertIsDisplayed()

        // Must not show version info, app descriptions, or promotional text
        composeRule.onNodeWithText("Version", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("AI-Powered", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Infinity Code", substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag("about_github_button").performClick()
        composeRule.onNodeWithTag("about_telegram_button").performClick()
        assertEquals(
            listOf(
                DEVELOPER_GITHUB_URL to GITHUB_APP_PACKAGES,
                DEVELOPER_TELEGRAM_URL to TELEGRAM_APP_PACKAGES,
            ),
            openedLinks,
        )

        composeRule.onNodeWithTag("about_back_button").performClick()
        assertTrue(backClicked)
    }

    @Test
    fun settingsAboutButton_invokesOnOpenAboutAndDrawerOmitsAbout() {
        var aboutOpened = false

        composeRule.setContent {
            InfinityCodeTheme {
                MainWorkspaceShell(
                    persistedState = PersistedInstallState(),
                    sessionState = InstallSessionUiState(),
                    chatState = ChatScreenUiState(),
                    modelCatalogState = ModelCatalogUiState(),
                    providers = emptyList(),
                    projectsState = ProjectsUiState(),
                    terminalState = TerminalUiState(),
                    settingsState = SettingsUiState(),
                    onComposerChange = {},
                    onVoiceResult = {},
                    onAttachFile = {},
                    onRemoveAttachment = {},
                    onSetProjectTag = {},
                    onSelectProvider = {},
                    onSelectCatalogModel = { _, _ -> },
                    onRefreshModels = {},
                    onSend = {},
                    onStopStreaming = {},
                    onRetryPrompt = {},
                    onRegenerate = {},
                    onContinueInNewSession = {},
                    onNewChat = {},
                    onOpenChatHistory = {},
                    onOpenOpenCodeManager = {},
                    onOpenProviderSetup = {},
                    onOpenModelSettings = {},
                    onOpenMcpManager = {},
                    onOpenPluginManager = {},
                    onOpenGitClient = {},
                    onOpenFileManager = {},
                    onOpenCodeEditor = {},
                    onOpenLinuxEnvironment = {},
                    onProjectSearchChange = {},
                    onProjectSortChange = {},
                    onCreateProject = { _, _ -> },
                    onImportProjectSaf = {},
                    onSelectProject = {},
                    onOpenProjectInFiles = {},
                    onOpenProjectInEditor = {},
                    onOpenProjectInTerminal = {},
                    onRenameProject = { _, _ -> },
                    onDuplicateProject = {},
                    onExportProject = { _, _ -> },
                    onDeleteProject = {},
                    onDismissProjectBanner = {},
                    onTerminalEnsureTab = {},
                    onTerminalNewTab = {},
                    onTerminalSelectTab = {},
                    onTerminalCloseTab = {},
                    onTerminalSendInput = { _, _ -> },
                    onTerminalSendRawBytes = {},
                    onTerminalSendCtrlC = {},
                    onTerminalToggleCtrl = {},
                    onTerminalToggleAlt = {},
                    onTerminalResize = { _, _ -> },
                    onTerminalClear = {},
                    onTerminalKill = {},
                    onTerminalRestart = {},
                    onTerminalCopyText = { "" },
                    onRefreshStorage = {},
                    onSetThemeMode = {},
                    onSetEditorFontSize = {},
                    onSetTerminalFontSize = {},
                    onSetHapticsEnabled = {},
                    onSetNotificationsEnabled = {},
                    onClearCache = {},
                    onBuildRedactedLogExport = { "" },
                    onClearAppData = {},
                    onDismissSettingsBanner = {},
                    onRetryStartServer = {},
                    onRepairOpenCode = {},
                    onOpenDiagnostics = {},
                    onOpenAbout = { aboutOpened = true },
                )
            }
        }

        composeRule.onNodeWithTag("home_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drawer_about_item").assertDoesNotExist()

        composeRule.onNodeWithTag("drawer_new_chat_item").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_tab_settings").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_about_button").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(aboutOpened)
    }

    @Test
    fun openExternalLinkPreferringApp_usesInstalledAppFirst() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launched = mutableListOf<Intent>()

        val result = openExternalLinkPreferringApp(
            context = context,
            url = DEVELOPER_GITHUB_URL,
            candidatePackages = GITHUB_APP_PACKAGES,
            intentLauncher = { launched += it },
        )

        assertTrue(result)
        assertEquals(1, launched.size)
        assertEquals(Intent.ACTION_VIEW, launched[0].action)
        assertEquals(DEVELOPER_GITHUB_URL, launched[0].dataString)
        assertEquals("com.github.android", launched[0].`package`)
    }

    @Test
    fun openExternalLinkPreferringApp_fallsBackToBrowserWhenAppsNotInstalled() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val attempts = mutableListOf<Intent>()

        val result = openExternalLinkPreferringApp(
            context = context,
            url = DEVELOPER_TELEGRAM_URL,
            candidatePackages = TELEGRAM_APP_PACKAGES,
            intentLauncher = { intent ->
                attempts += intent
                if (intent.`package` != null) {
                    throw ActivityNotFoundException("Not installed: ${intent.`package`}")
                }
            },
        )

        assertTrue(result)
        assertEquals(TELEGRAM_APP_PACKAGES.size + 1, attempts.size)
        assertEquals(TELEGRAM_APP_PACKAGES, attempts.dropLast(1).map { it.`package` })
        val fallback = attempts.last()
        assertEquals(Intent.ACTION_VIEW, fallback.action)
        assertEquals(DEVELOPER_TELEGRAM_URL, fallback.dataString)
        assertNull(fallback.`package`)
    }
}
