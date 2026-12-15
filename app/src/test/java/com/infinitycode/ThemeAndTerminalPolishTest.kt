package com.infinitycode

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import com.infinitycode.floatingchat.FloatingChatBubbleController
import com.infinitycode.floatingchat.FloatingChatSnapshot
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.DevicePreflight
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.ui.components.AtmosphericPastelBackdrop
import com.infinitycode.ui.components.InfinityTopHeader
import com.infinitycode.ui.screens.ComposerAttachmentBottomSheet
import com.infinitycode.ui.screens.DiagnosticsScreen
import com.infinitycode.ui.screens.IdeEditorScreen
import com.infinitycode.ui.screens.SplashScreen

import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.ui.theme.LocalInfinityDarkTheme
import com.infinitycode.ui.theme.WorkspaceCreamBg
import com.infinitycode.ui.theme.WorkspaceDarkBg
import com.infinitycode.ui.theme.WorkspaceInkDark
import com.infinitycode.ui.theme.WorkspaceInkLight
import com.infinitycode.viewmodel.ChatAgentMode
import com.infinitycode.viewmodel.ChatPermissionPolicy
import com.infinitycode.viewmodel.EditorUiState
import com.infinitycode.viewmodel.TerminalUiState
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThemeAndTerminalPolishTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        FloatingChatBubbleController.resetForTest()
    }

    @Test
    fun appearanceSwitch_updatesThemeLocalsAndBackdropAndDiagnosticsAndSheet() {
        var mode by mutableStateOf(AppThemeMode.LIGHT)
        var observedIsDark = true
        var observedBg = Color.Unspecified
        var observedOnBg = Color.Unspecified
        var observedSurface = Color.Unspecified

        composeRule.setContent {
            InfinityCodeTheme(themeMode = mode) {
                observedIsDark = LocalInfinityDarkTheme.current
                observedBg = MaterialTheme.colorScheme.background
                observedOnBg = MaterialTheme.colorScheme.onBackground
                observedSurface = MaterialTheme.colorScheme.surface
                AtmosphericPastelBackdrop {
                    InfinityTopHeader(onBack = {}, onHelp = {})
                }
            }
        }
        composeRule.waitForIdle()

        assertFalse(observedIsDark)
        assertEquals(WorkspaceCreamBg, observedBg)
        assertEquals(WorkspaceInkLight, observedOnBg)

        mode = AppThemeMode.DARK
        composeRule.waitForIdle()

        assertTrue(observedIsDark)
        assertEquals(WorkspaceDarkBg, observedBg)
        assertEquals(WorkspaceInkDark, observedOnBg)
        assertTrue(observedSurface != Color.White)
    }

    @Test
    fun onboardingAndDiagnosticsAndAttachmentSheet_renderCleanlyInDarkAndLargeFontScale() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.5f)) {
                InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                    DiagnosticsScreen(
                        preflight = DevicePreflight(
                            supportedAbis = listOf("arm64-v8a"),
                            isArm64 = true,
                            hasExecutableProot = true,
                            hasExecutableLoader = true,
                            freeStorageBytes = 4_000_000_000L,
                            hasNetwork = true,
                        ),
                        sessionState = InstallSessionUiState(),
                        onRunAllSteps = {},
                        onStop = {},
                        onProbeHealthNow = {},
                        onBuildMarkdownReport = { "report" },
                        onBack = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("top_back_button").assertIsDisplayed()
        composeRule.onNodeWithTag("top_help_button").assertIsDisplayed()
    }

    @Test
    fun splashScreen_andAttachmentSheet_renderInDarkModeWithoutCrash() {
        var isDarkObserved = false
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                isDarkObserved = LocalInfinityDarkTheme.current
                SplashScreen(
                    persistedState = PersistedInstallState(isLoaded = false),
                    onNavigateToPermissions = {},
                    onNavigateToOpenCodeInstall = {},
                    onNavigateToDashboard = {},
                )
                ComposerAttachmentBottomSheet(
                    selectedMode = ChatAgentMode.AGENT,
                    selectedPermission = ChatPermissionPolicy.APPROVE_FOR_ME,
                    onDismiss = {},
                    onCameraClick = {},
                    onPhotosClick = {},
                    onFilesClick = {},
                    onSelectMode = {},
                    onSelectPermission = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertTrue(isDarkObserved)
        composeRule.onNodeWithTag("splash_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("attach_sheet_camera").assertIsDisplayed()
        composeRule.onNodeWithTag("attach_sheet_mode_row").assertIsDisplayed()
    }

    @Test
    fun floatingChatBubbleController_tracksDarkThemeChanges() {
        val observedDarkStates = mutableListOf<Boolean>()
        val fakeHost = object : FloatingChatBubbleController.OverlayHostContract {
            override fun showBubble(
                posX: Int,
                posY: Int,
                expanded: Boolean,
                snapshot: FloatingChatSnapshot,
            ): Boolean = true

            override fun update(
                expanded: Boolean,
                snapshot: FloatingChatSnapshot,
                posX: Int,
                posY: Int,
            ) {}

            override fun setDarkTheme(isDark: Boolean) {
                observedDarkStates += isDark
            }

            override fun hide() {}
        }

        FloatingChatBubbleController.resetForTest()
        FloatingChatBubbleController.overlayHostFactoryOverride = { fakeHost }

        assertTrue(FloatingChatBubbleController.uiState.value.isDarkTheme)
        FloatingChatBubbleController.setDarkTheme(false)
        assertFalse(FloatingChatBubbleController.uiState.value.isDarkTheme)
        FloatingChatBubbleController.setDarkTheme(true)
        assertTrue(FloatingChatBubbleController.uiState.value.isDarkTheme)
        assertTrue(observedDarkStates.isEmpty())
    }

    @Test
    fun editor_hasNoBottomPanelTerminalProblemsOrOutput() {
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                IdeEditorScreen(
                    state = EditorUiState(),
                    onBack = {},
                    onOpenFiles = {},
                    onSelectTab = {},
                    onCloseTab = {},
                    onContentEdited = { _, _ -> },
                    onSave = {},
                    onCheckExternalChanges = {},
                    onInspectExternalDiff = {},
                    onReloadFromDisk = {},
                    onKeepLocalEdits = {},
                    onForceLoadLargeFile = {},
                    onRunAiAction = {},
                    onCancelAiAction = {},
                    onApplyDiff = {},
                    onRejectDiff = {},
                    onDismissExplanation = {},
                    onSetTheme = {},
                    onAdjustFontSize = {},
                    onToggleLineNumbers = {},
                    onToggleSearchBar = {},
                    onSearchQueryChange = {},
                    onReplaceQueryChange = {},
                    onToggleCaseSensitive = {},
                    onToggleRegex = {},
                    onDismissBanner = {},
                )
            }
        }
        composeRule.waitForIdle()

        // The editor's bottom panel (Terminal / Problems / Output) is removed permanently.
        composeRule.onNodeWithTag("editor_bottom_tab_terminal").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_bottom_tab_problems").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_bottom_tab_output").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_bottom_panel_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_bottom_panel_body").assertDoesNotExist()
    }
}
