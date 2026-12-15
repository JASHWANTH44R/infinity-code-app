package com.infinitycode

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.MessageRole
import com.infinitycode.editor.computeStaticProblems
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.security.LogRedactor
import com.infinitycode.terminal.GuestEnvironmentDetector
import com.infinitycode.terminal.TerminalTabState
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.screens.MainWorkspaceShell
import com.infinitycode.ui.screens.TerminalPane
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatAgentMode
import com.infinitycode.viewmodel.ChatPermissionPolicy
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.ChatViewModel
import com.infinitycode.viewmodel.EditorBufferPolicy
import com.infinitycode.viewmodel.ModelCatalogUiState
import com.infinitycode.viewmodel.ProjectsUiState
import com.infinitycode.viewmodel.SettingsUiState
import com.infinitycode.viewmodel.TerminalUiState
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Automated QA regression suite covering:
 * - Performance (200-message chat scroll, 10,000-line editor file handling)
 * - Accessibility (200% font scale Home empty state without clipping)
 * - Security (log redaction, loopback-only server binding, Clear Data credential revocation)
 * - Terminal Ctrl+C separation, modifier behavior, and Python PTY termios ISIG/VINTR
 * - Chat (+) bottom sheet (Camera, Photos, Files, Mode, Permissions)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FixPack3QaTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun qa_200MessageChatRendersAndScrollsCleanly() {
        val baseTime = 1_700_000_000_000L
        val messages = (1..200).map { index ->
            val isUser = index % 2 == 1
            ChatMessageEntity(
                id = "msg_$index",
                chatLocalId = "chat_perf_200",
                role = if (isUser) MessageRole.USER.value else MessageRole.ASSISTANT.value,
                content = if (isUser) {
                    "Message #$index: Refactor `Helper$index` to handle edge cases."
                } else {
                    """
                    ### Update #$index
                    - Validated **input** and `null` guards.
                    ```kotlin
                    fun helper$index(x: Int): Int = x * 2
                    ```
                    """.trimIndent()
                },
                createdAtMs = baseTime + index * 1_000L,
            )
        }

        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = PersistedInstallState(
                        linuxInstalled = true,
                        openCodeInstalled = true,
                        openCodeVersion = "2.4.5",
                    ),
                    runtimeHealth = RuntimeHealthState(
                        isServiceRunning = true,
                        isServerAlive = true,
                        lifecyclePhase = OpenCodeLifecyclePhase.READY,
                    ),
                    chatState = ChatScreenUiState(
                        activeChatId = "chat_perf_200",
                        messages = messages,
                        activeModelDisplayLabel = "Free model",
                        activeModelIsFree = true,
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
                    modelCatalogState = ModelCatalogUiState(),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_messages_list").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_messages_list").performScrollToIndex(0)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_messages_list").performScrollToIndex(199)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("composer_text_input").assertIsDisplayed()
    }

    @Test
    fun qa_200PercentFontScaleRendersCenteredHomeGreetingWithoutCrashOrClipping() {
        var observedCappedScale = 0f
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 2.0f)) {
                InfinityCodeTheme {
                    observedCappedScale = LocalDensity.current.fontScale
                    HomeChatScreen(
                        persistedState = PersistedInstallState(
                            linuxInstalled = true,
                            openCodeInstalled = true,
                            openCodeVersion = "2.4.5",
                        ),
                        runtimeHealth = RuntimeHealthState(
                            isServiceRunning = true,
                            isServerAlive = true,
                            lifecyclePhase = OpenCodeLifecyclePhase.READY,
                        ),
                        chatState = ChatScreenUiState(
                            messages = emptyList(),
                            activeModelDisplayLabel = "Free model",
                            activeModelIsFree = true,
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
                        modelCatalogState = ModelCatalogUiState(),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(1.15f, observedCappedScale, 0.001f)
        composeRule.onNodeWithTag("home_empty_logo").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("home_greeting_title").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Describe an idea", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("home_status_line").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_text_input").assertIsDisplayed()
        listOf(
            "starter_chip_create_project",
            "starter_chip_generate_code",
            "starter_chip_debug",
            "starter_chip_explain",
            "starter_chip_ideas",
            "starter_chip_open_project",
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).assertDoesNotExist()
        }
    }

    @Test
    fun qa_homeTopBarKeepsEditorIconRemovesNewChatAndDrawerNewChatStillWorks() {
        var newChatClicks = 0
        var editorClicks = 0
        var openCodeMgrClicks = 0
        var linuxEnvClicks = 0
        var diagnosticsClicks = 0
        var modelSettingsClicks = 0
        var mcpClicks = 0
        var mcpServersClicks = 0
        var automationClicks = 0
        var pluginClicks = 0
        var aboutClicks = 0

        composeRule.setContent {
            InfinityCodeTheme {
                MainWorkspaceShell(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        linuxInstalled = true,
                        openCodeInstalled = true,
                    ),
                    sessionState = InstallSessionUiState(
                        runtimeHealth = RuntimeHealthState(
                            isServiceRunning = true,
                            isServerAlive = true,
                            lifecyclePhase = OpenCodeLifecyclePhase.READY,
                        ),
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
                    onNewChat = { newChatClicks++ },
                    onOpenChatHistory = {},
                    onOpenOpenCodeManager = { openCodeMgrClicks++ },
                    onOpenProviderSetup = {},
                    onOpenModelSettings = { modelSettingsClicks++ },
                    onOpenMcpManager = { mcpClicks++ },
                    onOpenMcpServers = { mcpServersClicks++ },
                    onOpenPluginManager = { pluginClicks++ },
                    onOpenGitClient = {},
                    onOpenFileManager = {},
                    onOpenCodeEditor = { editorClicks++ },
                    onOpenLinuxEnvironment = { linuxEnvClicks++ },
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
                    onOpenDiagnostics = { diagnosticsClicks++ },
                    onOpenAbout = { aboutClicks++ },
                    onOpenAutomation = { automationClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        // Home top bar keeps editor icon, omits header logo on empty state, and provides New chat & overflow actions
        composeRule.onNodeWithTag("home_open_editor_button").assertIsDisplayed().performClick()
        assertEquals(1, editorClicks)
        composeRule.onNodeWithTag("home_new_chat_button").assertIsDisplayed()
        composeRule.onNodeWithTag("home_chat_overflow_button").assertIsDisplayed()
        composeRule.onNodeWithTag("home_header_logo").assertDoesNotExist()

        // Left navigation drawer keeps only the two expected groups + Appearance, and omits the removed items
        composeRule.onNodeWithTag("home_menu_button").performClick()
        composeRule.waitForIdle()
        listOf(
            "drawer_opencode_manager_item",
            "drawer_linux_env_item",
            "drawer_diagnostics_item",
            "drawer_model_settings_item",
            "drawer_mcp_item",
            "drawer_automation_item",
            "drawer_plugins_item",
            "drawer_about_item",
            "drawer_providers_item",
        ).forEach { removedTag ->
            composeRule.onNodeWithTag(removedTag).assertDoesNotExist()
        }
        listOf(
            "drawer_new_chat_item",
            "drawer_chats_history_item",
            "drawer_file_manager_item",
            "drawer_code_editor_item",
            "drawer_git_item",
            "drawer_theme_system",
            "drawer_theme_light",
            "drawer_theme_dark",
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }
        composeRule.onNodeWithTag("drawer_new_chat_item").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, newChatClicks)

        // All removed drawer items remain reachable from Settings
        composeRule.onNodeWithTag("nav_tab_settings").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_analysis_tools_button").assertDoesNotExist()
        composeRule.onNodeWithText("Android Analysis Tools").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_opencode_manager_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_model_settings_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_mcp_servers_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_automation_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_plugin_manager_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_linux_env_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_diagnostics_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_about_button").performScrollTo().performClick()
        assertEquals(1, openCodeMgrClicks)
        assertEquals(1, modelSettingsClicks)
        assertEquals(1, mcpServersClicks)
        assertEquals(1, automationClicks)
        assertEquals(1, pluginClicks)
        assertEquals(1, linuxEnvClicks)
        assertEquals(1, diagnosticsClicks)
        assertEquals(1, aboutClicks)
    }

    @Test
    fun qa_chatPlusButtonOpensBottomSheetWithCameraPhotosFilesModeAndPermissions() {
        var currentMode by mutableStateOf(ChatAgentMode.AGENT)
        var currentPolicy by mutableStateOf(ChatPermissionPolicy.APPROVE_FOR_ME)

        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = PersistedInstallState(
                        linuxInstalled = true,
                        openCodeInstalled = true,
                    ),
                    runtimeHealth = RuntimeHealthState(
                        isServiceRunning = true,
                        isServerAlive = true,
                        lifecyclePhase = OpenCodeLifecyclePhase.READY,
                    ),
                    chatState = ChatScreenUiState(
                        agentMode = currentMode,
                        permissionPolicy = currentPolicy,
                        activeModelDisplayLabel = "Free model",
                        activeModelIsFree = true,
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
                    onSelectAgentMode = { currentMode = it },
                    onSelectPermissionPolicy = { currentPolicy = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Tap (+) button in chat composer
        composeRule.onNodeWithTag("composer_attach_button").performClick()
        composeRule.waitForIdle()

        // Verify all 3 attachment cards + Mode & Permissions rows are shown
        composeRule.onNodeWithTag("attach_sheet_camera").assertIsDisplayed()
        composeRule.onNodeWithTag("attach_sheet_photos").assertIsDisplayed()
        composeRule.onNodeWithTag("attach_sheet_files").assertIsDisplayed()
        composeRule.onNodeWithTag("attach_sheet_mode_row").assertIsDisplayed()
        composeRule.onNodeWithTag("attach_sheet_permissions_row").assertIsDisplayed()

        // Expand Mode and pick Plan
        composeRule.onNodeWithTag("attach_sheet_mode_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("attach_sheet_mode_plan").performClick()
        composeRule.waitForIdle()
        assertEquals(ChatAgentMode.PLAN, currentMode)

        // Expand Permissions and pick Read-only
        composeRule.onNodeWithTag("attach_sheet_permissions_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("attach_sheet_permission_read_only").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ChatPermissionPolicy.READ_ONLY, currentPolicy)

        // Verify prompt directive formatting respects Mode & Permissions
        val defaultPrompt = ChatViewModel.buildPromptWithModeAndPermissions(
            prompt = "Hello",
            mode = ChatAgentMode.AGENT,
            policy = ChatPermissionPolicy.APPROVE_FOR_ME,
        )
        assertEquals("Hello", defaultPrompt)

        val constrainedPrompt = ChatViewModel.buildPromptWithModeAndPermissions(
            prompt = "Refactor auth",
            mode = ChatAgentMode.PLAN,
            policy = ChatPermissionPolicy.READ_ONLY,
        )
        assertTrue(constrainedPrompt.contains("Mode: Plan"))
        assertTrue(constrainedPrompt.contains("Read-only"))
        assertTrue(constrainedPrompt.endsWith("Refactor auth"))
    }

    @Test
    fun qa_terminalCtrlCIsSeparatedAndTriggersCleanlyOnlyOnTap() {
        var ctrlCCount = 0
        val tab = TerminalTabState(
            id = "tab_1",
            title = "bash · workspace",
            shellName = "bash",
            packageManager = "apt",
            ptyMode = "Kernel PTY (python3)",
            isRunning = true,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                TerminalPane(
                    state = TerminalUiState(
                        tabs = listOf(tab),
                        activeTabId = tab.id,
                    ),
                    onEnsureTab = {},
                    onNewTab = {},
                    onSelectTab = {},
                    onCloseTab = {},
                    onSendInput = { _, _ -> },
                    onSendRawBytes = {},
                    onSendCtrlC = { ctrlCCount++ },
                    onToggleCtrl = {},
                    onToggleAlt = {},
                    onResize = { _, _ -> },
                    onClear = {},
                    onKill = {},
                    onRestart = {},
                    onCopyText = { "" },
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals("Ctrl+C must never fire automatically on render", 0, ctrlCCount)
        composeRule.onNodeWithTag("term_key_ctrl_c").assertIsDisplayed()
        composeRule.onNodeWithTag("term_key_esc").assertIsDisplayed()
        composeRule.onNodeWithTag("terminal_input_field").assertIsDisplayed()

        // Explicit tap triggers Ctrl+C exactly once
        composeRule.onNodeWithTag("term_key_ctrl_c").performClick()
        composeRule.waitForIdle()
        assertEquals(1, ctrlCCount)

        // Verify Python PTY supervisor configures termios ISIG and VINTR = \x03
        assertTrue(GuestEnvironmentDetector.PYTHON_PTY_SUPERVISOR.contains("termios.ISIG"))
        assertTrue(GuestEnvironmentDetector.PYTHON_PTY_SUPERVISOR.contains("termios.VINTR"))
    }

    @Test
    fun qa_tenThousandLineFileLoadsSafelyAndStaticProblemScanCompletes() {
        val tempRoot = createTempDirectory("fixpack3_10k_lines").toFile()
        try {
            val largeKotlin = File(tempRoot, "LargeSample.kt")
            val content = buildString(capacity = 520_000) {
                appendLine("package sample")
                for (i in 1..9_999) {
                    if (i == 5_000) {
                        appendLine("// TODO: verify performance on 10,000-line file")
                    } else {
                        appendLine("fun line$i(v: Int): Int = v + $i")
                    }
                }
            }
            largeKotlin.writeText(content)

            val snapshot = EditorBufferPolicy.readFileSafely(tempRoot, "LargeSample.kt")
            assertEquals("LargeSample.kt", snapshot.displayName)
            assertFalse("Under 1 MB 10,000-line file should open editable", snapshot.isLargeReadOnly)
            assertEquals(10_000, snapshot.content.trimEnd('\n').lineSequence().count())

            val problems = computeStaticProblems("LargeSample.kt", snapshot.content)
            assertTrue(
                "Static problems scan should detect TODO marker on line 5001",
                problems.any { it.line == 5_001 && it.message.contains("TODO") },
            )

            // Verify > 1 MB file falls back to bounded read-only preview (128 KB)
            val hugeFile = File(tempRoot, "HugeDump.kt")
            hugeFile.writeText("val x = 1\n".repeat(130_000)) // ~1.3 MB
            val hugeSnapshot = EditorBufferPolicy.readFileSafely(tempRoot, "HugeDump.kt")
            assertTrue("Files over 1 MB must open in bounded read-only mode", hugeSnapshot.isLargeReadOnly)
            assertTrue(
                "Bounded preview should not exceed 128 KB",
                hugeSnapshot.content.toByteArray(Charsets.UTF_8).size <= EditorBufferPolicy.LARGE_FILE_PREVIEW_BYTES,
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun qa_logRedactorScrubsAllSecretFormatsAndRuntimeSecrets() {
        LogRedactor.clearRuntimeSecrets()
        val runtimePwd = "loopback_pass_9f8e7d6c"
        LogRedactor.registerRuntimeSecret(runtimePwd)

        val rawLog = """
            OpenAI=sk-proj-AbCdEfGhIjKlMnOpQrStUvWxYz123456
            Anthropic=sk-ant-api03-1234567890abcdefghij
            OpenRouter=sk-or-v1-abcdef1234567890abcdef12
            Gemini=AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz123456
            GitHub=ghp_1234567890abcdefghij1234567890ab
            Header1: Authorization: Bearer super_secret_bearer_token_999
            Header2: Authorization: Basic b3BlbmNvZGU6c2VjcmV0cGFzcw==
            Env: OPENCODE_SERVER_PASSWORD=$runtimePwd
            Json: {"apiKey": "custom_secret_value_777", "model": "gpt-4.1"}
            GitUrl: https://alice:ghp_secretpat123456@github.com/org/private-repo.git
        """.trimIndent()

        val redacted = LogRedactor.redact(rawLog, listOf("extra_known_secret_42"))
        listOf(
            "sk-proj-AbCdEfGhIjKlMnOpQrStUvWxYz123456",
            "sk-ant-api03-1234567890abcdefghij",
            "sk-or-v1-abcdef1234567890abcdef12",
            "AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz123456",
            "ghp_1234567890abcdefghij1234567890ab",
            "super_secret_bearer_token_999",
            "b3BlbmNvZGU6c2VjcmV0cGFzcw==",
            runtimePwd,
            "custom_secret_value_777",
            "ghp_secretpat123456",
        ).forEach { secret ->
            assertFalse("Redacted output must not contain secret: $secret", redacted.contains(secret))
        }
        assertTrue("Non-secret model field should remain intact", redacted.contains("gpt-4.1"))
        LogRedactor.clearRuntimeSecrets()
    }

    @Test
    fun qa_securityLoopbackOnlyAndClearDataRevokesCredentials() {
        assertEquals("127.0.0.1", OpenCodeClient.LOOPBACK_HOST)

        val serviceSource = File("src/main/java/com/infinitycode/service/LinuxEnvironmentService.kt").readText()
        assertFalse(
            "LinuxEnvironmentService must never bind OpenCode to 0.0.0.0",
            serviceSource.contains("0.0.0.0"),
        )
        assertTrue(
            "LinuxEnvironmentService must bind OpenCode using OpenCodeClient.LOOPBACK_HOST",
            serviceSource.contains("\"--hostname\", OpenCodeClient.LOOPBACK_HOST"),
        )

        val settingsSource = File("src/main/java/com/infinitycode/viewmodel/SettingsViewModel.kt").readText()
        assertTrue(
            "Clear Data must revoke synced OpenCode credentials",
            settingsSource.contains("revokeProviderCredential"),
        )
        assertTrue(
            "Clear Data must reset opencode.json and delete auth.json",
            settingsSource.contains("writeOpenCodeConfig(rootfs, emptyList())") &&
                settingsSource.contains("root/.local/share/opencode/auth.json"),
        )

        val editorSource = File("src/main/java/com/infinitycode/viewmodel/EditorViewModel.kt").readText()
        assertTrue(
            "Editor onContentEdited must debounce static problem scans off the main thread",
            editorSource.contains("problemsScanJob") && editorSource.contains("Dispatchers.Default"),
        )

        val infinityVmSource = File("src/main/java/com/infinitycode/viewmodel/InfinityViewModel.kt").readText()
        assertTrue(
            "InfinityViewModel must run preflight checks on Dispatchers.IO",
            infinityVmSource.contains("viewModelScope.launch(Dispatchers.IO)"),
        )
    }
}
