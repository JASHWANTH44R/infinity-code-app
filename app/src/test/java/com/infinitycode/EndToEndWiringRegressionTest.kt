package com.infinitycode

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.ChatRepository
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.MessageRole
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.ui.screens.BrowserScreen
import com.infinitycode.ui.screens.MainWorkspaceShell
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.BrowserViewModel
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.ChatViewModel
import com.infinitycode.viewmodel.EditorViewModel
import com.infinitycode.viewmodel.LinuxEnvironmentViewModel
import com.infinitycode.viewmodel.ModelCatalogUiState
import com.infinitycode.viewmodel.ProjectsUiState
import com.infinitycode.viewmodel.SettingsUiState
import com.infinitycode.viewmodel.SettingsViewModel
import com.infinitycode.viewmodel.TerminalUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EndToEndWiringRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("infinity_browser_prefs", android.content.Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun collectWebViews(root: View, out: MutableList<WebView>) {
        if (root is WebView) {
            out.add(root)
        } else if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                collectWebViews(root.getChildAt(i), out)
            }
        }
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            if (predicate()) return
            Thread.sleep(25L)
        }
        ShadowLooper.idleMainLooper()
        assertTrue("Condition did not become true within ${timeoutMs}ms", predicate())
    }

    @Test
    fun browserTabSwitchingSwapsDisplayedWebViewAndBackHandlerNavigatesHistory() {
        val vm = BrowserViewModel(app)
        var rootView: View? = null
        var backDispatcherOwner: androidx.activity.OnBackPressedDispatcherOwner? = null
        var exitCount = 0

        composeRule.setContent {
            val state = vm.uiState.collectAsStateWithLifecycle().value
            rootView = LocalView.current
            backDispatcherOwner = LocalOnBackPressedDispatcherOwner.current
            InfinityCodeTheme {
                BrowserScreen(
                    uiState = state,
                    onAddressInputChange = vm::updateAddressInput,
                    onNavigate = { url -> vm.navigateTo(url) },
                    onBack = vm::requestBack,
                    onForward = vm::requestForward,
                    onReload = vm::requestReload,
                    onStop = vm::requestStop,
                    onNewTab = { vm.openNewTab() },
                    onSelectTab = vm::selectTab,
                    onCloseTab = vm::closeTab,
                    onCloseAllTabs = vm::closeAllTabs,
                    onUndoCloseAllTabs = vm::undoCloseAllTabs,
                    onDismissUndoCloseAll = vm::dismissUndoCloseAll,
                    onToggleBookmark = vm::toggleBookmarkForActiveTab,
                    onAddBookmark = vm::addBookmark,
                    onRemoveBookmark = vm::removeBookmark,
                    onClearHistory = vm::clearHistory,
                    onClearConsole = vm::clearConsoleForActiveTab,
                    onWebPageStarted = vm::recordWebPageStarted,
                    onWebProgress = vm::recordWebProgress,
                    onWebPageFinished = vm::recordWebPageFinished,
                    onWebError = vm::recordWebError,
                    onConsoleMessage = vm::recordConsoleMessage,
                    onJsDialog = vm::onJsDialog,
                    onAnswerJsDialog = vm::answerJsDialog,
                    onUnlockAgent = vm::unlockAgentControl,
                    onConsumeUploadPath = vm::consumePendingUploadPath,
                    enableLiveWebView = true,
                    onExitBrowser = { exitCount++ },
                )
            }
        }

        // Navigate tab 1
        composeRule.runOnIdle {
            vm.navigateTo("http://127.0.0.1:3001")
        }
        composeRule.waitForIdle()
        val tab1Id = vm.uiState.value.activeTab!!.id
        val attachedTab1 = mutableListOf<WebView>()
        composeRule.runOnIdle { collectWebViews(rootView!!, attachedTab1) }
        assertEquals(1, attachedTab1.size)
        val tab1WebView = attachedTab1.single()

        // Open tab 2 and verify a DIFFERENT WebView instance is now attached on screen (not stuck on tab 1's WebView).
        composeRule.runOnIdle {
            vm.openNewTab("http://127.0.0.1:3002")
        }
        composeRule.waitForIdle()
        val tab2Id = vm.uiState.value.activeTab!!.id
        assertNotEquals(tab1Id, tab2Id)
        val attachedTab2 = mutableListOf<WebView>()
        composeRule.runOnIdle { collectWebViews(rootView!!, attachedTab2) }
        assertEquals(1, attachedTab2.size)
        val tab2WebView = attachedTab2.single()
        assertNotEquals(
            "Switching browser tabs must attach the selected tab's WebView rather than keeping tab 1's view",
            System.identityHashCode(tab1WebView),
            System.identityHashCode(tab2WebView),
        )

        // Switching back to tab 1 reattaches tab 1's pooled WebView instance.
        composeRule.runOnIdle {
            vm.selectTab(tab1Id)
        }
        composeRule.waitForIdle()
        val reattachedTab1 = mutableListOf<WebView>()
        composeRule.runOnIdle { collectWebViews(rootView!!, reattachedTab1) }
        assertEquals(1, reattachedTab1.size)
        assertEquals(
            System.identityHashCode(tab1WebView),
            System.identityHashCode(reattachedTab1.single()),
        )

        // System Back when activeTab.canGoBack == true triggers onBack (goBackNonce++) instead of exiting.
        val initialBackNonce = vm.uiState.value.activeTab!!.goBackNonce
        composeRule.runOnIdle {
            vm.recordWebPageFinished(
                tabId = tab1Id,
                url = "http://127.0.0.1:3001/docs",
                title = "Docs",
                canGoBack = true,
                canGoForward = false,
            )
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            backDispatcherOwner!!.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals(initialBackNonce + 1, vm.uiState.value.activeTab!!.goBackNonce)
        assertEquals(0, exitCount)
    }

    @Test
    fun linuxReinstallDistroSyncsSelectedDistroInViewModelAndPreferences() {
        val prefsRepo = InstallPreferencesRepository(app)
        runBlocking(Dispatchers.IO) {
            prefsRepo.setSelectedDistro(LinuxDistro.UBUNTU_24_04)
        }

        val vm = LinuxEnvironmentViewModel(app)
        var navigated = false
        vm.reinstallDistro(LinuxDistro.ALPINE_EXPERIMENTAL) {
            navigated = true
        }

        assertTrue(navigated)
        assertEquals(LinuxDistro.ALPINE_EXPERIMENTAL, vm.uiState.value.selectedDistro)
        waitUntil { runBlocking(Dispatchers.IO) { prefsRepo.getSnapshot().selectedDistro == LinuxDistro.ALPINE_EXPERIMENTAL } }
        assertEquals(
            LinuxDistro.ALPINE_EXPERIMENTAL,
            runBlocking(Dispatchers.IO) { prefsRepo.getSnapshot().selectedDistro },
        )
    }

    @Test
    fun editorFontSizeSynchronizesBidirectionallyWithSettingsPreferences() {
        val prefsRepo = InstallPreferencesRepository(app)
        runBlocking(Dispatchers.IO) {
            prefsRepo.setEditorFontSizeSp(14)
        }

        val settingsVm = SettingsViewModel(app)
        val editorVm = EditorViewModel(app)
        ShadowLooper.idleMainLooper()

        settingsVm.setEditorFontSizeSp(19)
        waitUntil(timeoutMs = 20_000L) {
            runBlocking(Dispatchers.IO) { prefsRepo.getSnapshot().editorFontSizeSp == 19 }
        }
        waitUntil(timeoutMs = 20_000L) {
            kotlin.math.abs(editorVm.uiState.value.fontSizeSp - 19f) < 0.1f
        }
        assertEquals(19f, editorVm.uiState.value.fontSizeSp, 0.01f)

        editorVm.adjustFontSize(-3f)
        waitUntil(timeoutMs = 20_000L) {
            runBlocking(Dispatchers.IO) { prefsRepo.getSnapshot().editorFontSizeSp == 16 }
        }
        assertEquals(16, runBlocking(Dispatchers.IO) { prefsRepo.getSnapshot().editorFontSizeSp })
    }

    @Test
    fun forkAndOpenChatRestoreModelAndReasoningVariantWithoutLeaking() {
        val db = InfinityDatabase.getInstance(app)
        val catalogDao = db.modelCatalogDao()
        val chatRepo = ChatRepository(db.chatDao())
        val (chatA, chatB) = runBlocking(Dispatchers.IO) {
            catalogDao.replaceCatalog(
                listOf(
                    CachedCatalogModelEntity(
                        compositeId = "openai/gpt-5",
                        providerId = "openai",
                        providerName = "OpenAI",
                        modelId = "gpt-5",
                        modelName = "GPT-5",
                        isFree = false,
                        isConnected = true,
                        usableNow = true,
                        requiresApiKey = true,
                        contextWindow = 128_000,
                        maxOutputTokens = 16_000,
                        costInputPerMillion = 1.0,
                        costOutputPerMillion = 2.0,
                        supportsReasoning = true,
                        supportsTools = true,
                        supportsVision = true,
                        status = "active",
                        variantsCsv = "low,high",
                        fetchedAtMs = 1_000L,
                    ),
                    CachedCatalogModelEntity(
                        compositeId = "anthropic/claude-sonnet",
                        providerId = "anthropic",
                        providerName = "Anthropic",
                        modelId = "claude-sonnet",
                        modelName = "Claude Sonnet",
                        isFree = false,
                        isConnected = true,
                        usableNow = true,
                        requiresApiKey = true,
                        contextWindow = 200_000,
                        maxOutputTokens = 8_000,
                        costInputPerMillion = 3.0,
                        costOutputPerMillion = 15.0,
                        supportsReasoning = true,
                        supportsTools = true,
                        supportsVision = true,
                        status = "active",
                        variantsCsv = "low,medium",
                        fetchedAtMs = 1_000L,
                    ),
                ),
            )
            val a = chatRepo.createSession(
                openCodeSessionId = null,
                title = "Chat A",
                isCustomTitle = true,
                providerId = "openai",
                modelId = "gpt-5",
                reasoningVariant = "high",
                nowMs = 1_000L,
            )
            chatRepo.appendMessage(a.localId, MessageRole.USER, "Hello A", nowMs = 1_001L)

            val b = chatRepo.createSession(
                openCodeSessionId = "oc_b",
                title = "Archived B",
                isCustomTitle = true,
                providerId = "anthropic",
                modelId = "claude-sonnet",
                reasoningVariant = "low",
                nowMs = 2_000L,
            )
            chatRepo.appendMessage(b.localId, MessageRole.USER, "Hello B", nowMs = 2_001L)
            chatRepo.setArchived(b.localId, true, nowMs = 2_002L)
            a to b
        }

        val chatVm = ChatViewModel(app)
        waitUntil { chatVm.modelCatalogUiState.value.models.size >= 2 }

        chatVm.openChat(chatA.localId)
        waitUntil { chatVm.chatUiState.value.activeSession?.localId == chatA.localId }
        val stateA = chatVm.chatUiState.value
        assertEquals("openai", stateA.selectedCatalogProviderId)
        assertEquals("gpt-5", stateA.selectedCatalogModelId)
        assertEquals("high", stateA.selectedReasoningVariant)
        assertEquals(listOf("low", "high"), stateA.activeModelVariants)

        var forkOpened = false
        chatVm.forkChat(chatB.localId) {
            forkOpened = true
        }
        waitUntil { forkOpened }
        val forkedState = chatVm.chatUiState.value
        val forkedSession = forkedState.activeSession
        assertNotNull(forkedSession)
        assertNotEquals(chatA.localId, forkedSession!!.localId)
        assertNotEquals(chatB.localId, forkedSession.localId)
        assertFalse(forkedSession.isArchived)
        assertEquals("Archived B (fork)", forkedSession.title)
        assertEquals("anthropic", forkedState.selectedCatalogProviderId)
        assertEquals("claude-sonnet", forkedState.selectedCatalogModelId)
        assertEquals("low", forkedState.selectedReasoningVariant)
        assertEquals(listOf("low", "medium"), forkedState.activeModelVariants)

        chatVm.startNewChat(eagerCreateRemoteSession = false)
        val freshState = chatVm.chatUiState.value
        assertNull(freshState.activeSession)
        assertNull(freshState.selectedCatalogProviderId)
        assertNull(freshState.selectedCatalogModelId)
        assertNull(freshState.selectedReasoningVariant)
    }

    @Test
    fun themeHapticsDisabledReplacesHostHapticFeedbackWithNoOp() {
        var hostCalls = 0
        val spyHaptics = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                hostCalls++
            }
        }
        var hapticsEnabled by mutableStateOf(false)
        var capturedHaptics: HapticFeedback? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides spyHaptics) {
                InfinityCodeTheme(themeMode = AppThemeMode.DARK, hapticsEnabled = hapticsEnabled) {
                    capturedHaptics = LocalHapticFeedback.current
                }
            }
        }
        composeRule.waitForIdle()

        capturedHaptics!!.performHapticFeedback(HapticFeedbackType.LongPress)
        assertEquals(0, hostCalls)

        hapticsEnabled = true
        composeRule.waitForIdle()
        capturedHaptics.performHapticFeedback(HapticFeedbackType.LongPress)
        assertEquals(1, hostCalls)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp")
    fun drawerAppearanceSectionAnchorsFlushAtBottomOnPortraitScreen() {
        var mode by mutableStateOf(AppThemeMode.LIGHT)
        composeRule.setContent {
            InfinityCodeTheme(themeMode = mode) {
                Box(modifier = androidx.compose.ui.Modifier.size(width = 360.dp, height = 800.dp)) {
                    MainWorkspaceShell(
                        persistedState = PersistedInstallState(
                            linuxInstalled = true,
                            openCodeInstalled = true,
                            themeMode = mode,
                        ),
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
                        onSetThemeMode = { mode = it },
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
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_menu_button").performClick()
        composeRule.waitForIdle()

        val drawerBounds = composeRule.onNodeWithTag("workspace_navigation_drawer").getBoundsInRoot()
        val lastItemBounds = composeRule.onNodeWithTag("drawer_git_item").getBoundsInRoot()
        val appearanceBounds = composeRule.onNodeWithTag("drawer_appearance_section").getBoundsInRoot()

        val gapBelowAppearance = drawerBounds.bottom - appearanceBounds.bottom
        val gapAboveAppearance = appearanceBounds.top - lastItemBounds.bottom
        assertTrue(
            "Expected Appearance near bottom (gapBelow=$gapBelowAppearance), but large empty gap remained",
            gapBelowAppearance <= 24.dp,
        )
        assertTrue(
            "Expected leftover vertical space to expand above Appearance (gapAbove=$gapAboveAppearance)",
            gapAboveAppearance >= 100.dp,
        )

        // Switching to Dark theme inside the drawer keeps Appearance anchored at bottom
        composeRule.onNodeWithTag("drawer_theme_dark").performClick()
        composeRule.waitForIdle()
        assertEquals(AppThemeMode.DARK, mode)
        val darkGapBelow = composeRule.onNodeWithTag("workspace_navigation_drawer").getBoundsInRoot().bottom -
            composeRule.onNodeWithTag("drawer_appearance_section").getBoundsInRoot().bottom
        assertTrue("Dark theme drawer gapBelow=$darkGapBelow should stay <= 24.dp", darkGapBelow <= 24.dp)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h340dp")
    fun drawerAppearanceSectionScrollsIntoViewOnLandscapeOrLargeFontScale() {
        var selectedMode = AppThemeMode.SYSTEM
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 1.5f)) {
                InfinityCodeTheme(themeMode = selectedMode) {
                    Box(modifier = androidx.compose.ui.Modifier.size(width = 640.dp, height = 340.dp)) {
                        MainWorkspaceShell(
                            persistedState = PersistedInstallState(
                                linuxInstalled = true,
                                openCodeInstalled = true,
                                themeMode = selectedMode,
                            ),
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
                            onSetThemeMode = { selectedMode = it },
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
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_menu_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("drawer_appearance_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_theme_light").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(AppThemeMode.LIGHT, selectedMode)
    }
}
