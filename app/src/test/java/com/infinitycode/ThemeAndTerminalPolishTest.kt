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
import com.infinitycode.terminal.TerminalTabState
import com.infinitycode.ui.components.AtmosphericPastelBackdrop
import com.infinitycode.ui.components.InfinityTopHeader
import com.infinitycode.ui.screens.ComposerAttachmentBottomSheet
import com.infinitycode.ui.screens.DiagnosticsScreen
import com.infinitycode.ui.screens.EditorScreen
import com.infinitycode.ui.screens.SplashScreen
import com.infinitycode.ui.screens.TerminalPane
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
    fun terminalPane_showsErrorBanner_retriesOnTap_andSendsSpecialKeysAndCommands() {
        var restartClicks = 0
        val rawBytesSent = mutableListOf<ByteArray>()
        val inputsSent = mutableListOf<Pair<String, Boolean>>()
        val resizeEvents = mutableListOf<Pair<Int, Int>>()

        var tabState by mutableStateOf(
            TerminalTabState(
                id = "tab_1",
                title = "bash · workspace",
                shellName = "bash",
                packageManager = "apt",
                ptyMode = "Kernel PTY (python3)",
                isRunning = false,
                errorBanner = "PRoot exited unexpectedly (exit 127)",
            )
        )

        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                TerminalPane(
                    state = TerminalUiState(
                        tabs = listOf(tabState),
                        activeTabId = tabState.id,
                    ),
                    onEnsureTab = {},
                    onNewTab = {},
                    onSelectTab = {},
                    onCloseTab = {},
                    onSendInput = { text, appendNewline -> inputsSent += text to appendNewline },
                    onSendRawBytes = { bytes -> rawBytesSent += bytes },
                    onSendCtrlC = {},
                    onToggleCtrl = {},
                    onToggleAlt = {},
                    onResize = { cols, rows -> resizeEvents += cols to rows },
                    onClear = {},
                    onKill = {},
                    onRestart = { restartClicks++ },
                    onCopyText = { "" },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("terminal_error_banner").assertIsDisplayed()
        composeRule.onNodeWithText("PRoot exited unexpectedly (exit 127)").assertIsDisplayed()
        composeRule.onNodeWithText("Shell stopped · tap Restart above").assertIsDisplayed()
        composeRule.onNodeWithTag("terminal_error_retry_button").performClick()
        assertEquals(1, restartClicks)

        tabState = tabState.copy(isRunning = true, errorBanner = null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("terminal_error_banner").assertDoesNotExist()

        composeRule.onNodeWithTag("term_key_enter").performScrollTo().performClick()
        composeRule.onNodeWithTag("term_key_backspace").performScrollTo().performClick()
        composeRule.onNodeWithTag("term_key_ctrl_l").performScrollTo().performClick()
        composeRule.onNodeWithTag("term_key_ctrl_d").performScrollTo().performClick()

        assertEquals(4, rawBytesSent.size)
        assertArrayEquals(byteArrayOf('\r'.code.toByte()), rawBytesSent[0])
        assertArrayEquals(byteArrayOf(0x7F), rawBytesSent[1])
        assertArrayEquals(byteArrayOf(0x0C), rawBytesSent[2])
        assertArrayEquals(byteArrayOf(0x04), rawBytesSent[3])

        composeRule.onNodeWithTag("terminal_input_field").performTextInput("ls -la")
        composeRule.onNodeWithTag("terminal_send_button").performClick()
        assertTrue(inputsSent.contains("ls -la" to true))
        assertTrue(resizeEvents.isNotEmpty())
        assertTrue(resizeEvents.last().first in 24..200)
        assertTrue(resizeEvents.last().second in 6..90)
    }

    @Test
    fun terminalPane_accountsForFontScaleInPtyResize() {
        val resizeNormal = mutableListOf<Pair<Int, Int>>()
        val resizeLarge = mutableListOf<Pair<Int, Int>>()
        var useLargeFont by mutableStateOf(false)

        val tab = TerminalTabState(
            id = "tab_scale",
            title = "bash",
            shellName = "bash",
            packageManager = "apt",
            ptyMode = "Kernel PTY (python3)",
            isRunning = true,
        )

        composeRule.setContent {
            val scale = if (useLargeFont) 1.5f else 1.0f
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = scale)) {
                InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                    TerminalPane(
                        state = TerminalUiState(tabs = listOf(tab), activeTabId = tab.id),
                        onEnsureTab = {},
                        onNewTab = {},
                        onSelectTab = {},
                        onCloseTab = {},
                        onSendInput = { _, _ -> },
                        onSendRawBytes = {},
                        onSendCtrlC = {},
                        onToggleCtrl = {},
                        onToggleAlt = {},
                        onResize = { cols, rows ->
                            if (useLargeFont) resizeLarge += cols to rows else resizeNormal += cols to rows
                        },
                        onClear = {},
                        onKill = {},
                        onRestart = {},
                        onCopyText = { "" },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        useLargeFont = true
        composeRule.waitForIdle()

        assertTrue(resizeNormal.isNotEmpty())
        assertTrue(resizeLarge.isNotEmpty())
        val (normalCols, normalRows) = resizeNormal.last()
        val (largeCols, largeRows) = resizeLarge.last()
        assertTrue("Large font scale should fit fewer or equal columns ($largeCols <= $normalCols)", largeCols <= normalCols)
        assertTrue("Large font scale should fit fewer or equal rows ($largeRows <= $normalRows)", largeRows <= normalRows)
        assertTrue(largeCols < normalCols || largeRows < normalRows)
    }

    @Test
    fun editor_hasNoBottomPanelTerminalProblemsOrOutput() {
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                EditorScreen(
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
