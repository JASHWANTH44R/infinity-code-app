package com.infinitycode

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.ChatSessionEntity
import com.infinitycode.data.db.MessageRole
import com.infinitycode.editor.antigem.AntiGemLanguages
import com.infinitycode.editor.antigem.UniversalCodeLanguage
import io.github.rosemoe.sora.langs.java.JavaLanguage
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeCommand
import com.infinitycode.engine.OpenCodeStreamEvent
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.components.MarkdownBlock
import com.infinitycode.ui.components.parseMarkdownBlocks
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.screens.MainWorkspaceShell
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatAgentMode
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.ComposerAttachment
import com.infinitycode.viewmodel.ModelCatalogUiState
import com.infinitycode.viewmodel.ProjectsUiState
import com.infinitycode.viewmodel.SessionUsageSummary
import com.infinitycode.viewmodel.SettingsUiState
import com.infinitycode.viewmodel.TerminalUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FixPackFinal2Test {

    @get:Rule
    val composeRule = createComposeRule()

    private val readyHealth = RuntimeHealthState(
        isServiceRunning = true,
        isServerAlive = true,
        lifecyclePhase = OpenCodeLifecyclePhase.READY,
    )

    private val installedState = PersistedInstallState(
        linuxInstalled = true,
        openCodeInstalled = true,
        openCodeVersion = "2.5.0",
    )

    @Test
    fun item1_modelChipStaysInBottomRowWhenAttachmentAndTagsAdded_largeFontAndDarkTheme() {
        val attachment = ComposerAttachment(
            uriString = "content://com.infinitycode/test.kt",
            name = "MainActivity.kt",
            mimeType = "text/x-kotlin",
            sizeBytes = 2048L,
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.35f)) {
                InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                    HomeChatScreen(
                        persistedState = installedState,
                        runtimeHealth = readyHealth,
                        chatState = ChatScreenUiState(
                            attachments = listOf(attachment),
                            pendingProjectName = "infinity-app",
                            agentMode = ChatAgentMode.PLAN,
                            activeModelDisplayLabel = "Claude Sonnet 4",
                            activeModelIsFree = false,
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
        }

        composeRule.onNodeWithTag("home_empty_logo").assertIsDisplayed()
        composeRule.onNodeWithTag("home_greeting_title").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_context_chip_row").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_bottom_row").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_provider_selector").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_attach_button").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_send_button").assertIsDisplayed()

        // Verify model selector sits horizontally aligned in the bottom row alongside attach & send
        val bottomRowBounds = composeRule.onNodeWithTag("composer_bottom_row").getUnclippedBoundsInRoot()
        val modelChipBounds = composeRule.onNodeWithTag("composer_provider_selector").getUnclippedBoundsInRoot()
        val attachBounds = composeRule.onNodeWithTag("composer_attach_button").getUnclippedBoundsInRoot()
        assertTrue(
            "Model chip top (${modelChipBounds.top}) should be within bottom row (${bottomRowBounds.top}..${bottomRowBounds.bottom})",
            modelChipBounds.top >= bottomRowBounds.top && modelChipBounds.bottom <= bottomRowBounds.bottom,
        )
        assertTrue(
            "Model chip should be to the right of attach button",
            modelChipBounds.left >= attachBounds.right,
        )
    }

    @Test
    fun item3_antiGemLanguagesCoverCoreExtensionsAndFallBackCleanly() {
        val expectedLabels = listOf(
            "kt" to "Kotlin",
            "java" to "Java",
            "py" to "Python",
            "js" to "JavaScript",
            "ts" to "TypeScript",
            "html" to "HTML/XML",
            "css" to "CSS",
            "json" to "JSON",
            "md" to "Markdown",
            "sh" to "Shell",
            "yaml" to "YAML",
            "c" to "C",
            "cpp" to "C++",
            "rs" to "Rust",
            "go" to "Go",
        )
        expectedLabels.forEach { (ext, expectedLabel) ->
            assertEquals("Expected label for .$ext", expectedLabel, AntiGemLanguages.labelFor(ext))
        }
        assertEquals("Plain text", AntiGemLanguages.labelFor("unknownext"))
        assertTrue(AntiGemLanguages.languageForExtension("kt") is JavaLanguage)
        assertTrue(AntiGemLanguages.languageForExtension("java") is JavaLanguage)
        assertTrue(AntiGemLanguages.languageForExtension("py") is UniversalCodeLanguage)
        assertTrue(AntiGemLanguages.languageForExtension("unknownext") is UniversalCodeLanguage)
    }

    @Test
    fun item5_markdownTableParserExtractsHeadersAndRows() {
        val md = """
            Intro line.

            | Language | Runtime | Status |
            | --- | :---: | ---: |
            | Kotlin | JVM | Ready |
            | Rust | Native | Ready |

            ```kotlin
            val x = 42
            ```
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        val table = blocks.filterIsInstance<MarkdownBlock.Table>().singleOrNull()
        assertNotNull("Expected a parsed Markdown table block", table)
        assertEquals(listOf("Language", "Runtime", "Status"), table!!.headers)
        assertEquals(2, table.rows.size)
        assertEquals(listOf("Kotlin", "JVM", "Ready"), table.rows[0])
        assertEquals(listOf("Rust", "Native", "Ready"), table.rows[1])
    }

    @Test
    fun item5_optionalUiElementsStayHiddenWhenOpenCodeOmitsData() {
        val msgNoReasoning = ChatMessageEntity(
            id = "m_plain",
            chatLocalId = "c1",
            role = MessageRole.ASSISTANT.value,
            content = "Plain answer without reasoning or usage.",
            createdAtMs = 1_700_000_000_000L,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = installedState,
                    runtimeHealth = readyHealth,
                    chatState = ChatScreenUiState(
                        activeChatId = "c1",
                        messages = listOf(msgNoReasoning),
                        activeModelDisplayLabel = "GPT-4o",
                        activeModelVariants = emptyList(),
                        sessionUsage = SessionUsageSummary(),
                        hasWebSearchTool = false,
                        availableCommands = emptyList(),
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

        // Strict truthfulness: hide thought block, usage chip, thinking chip, and web-search button when no real data exists;
        // also hide '/' button from composer and hide home_status_line when conversation already has messages.
        composeRule.onNodeWithTag("thought_block_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_usage_chip").assertDoesNotExist()
        composeRule.onNodeWithTag("composer_variant_selector").assertDoesNotExist()
        composeRule.onNodeWithTag("composer_thinking_chip").assertDoesNotExist()
        composeRule.onNodeWithTag("composer_slash_button").assertDoesNotExist()
        composeRule.onNodeWithTag("composer_web_search_button").assertDoesNotExist()
        composeRule.onNodeWithTag("home_status_line").assertDoesNotExist()
    }

    @Test
    fun item5_realThoughtBlockUsageChipVariantsSlashCommandsAndMessageActionsWork() {
        val assistantMsg = ChatMessageEntity(
            id = "m_rich",
            chatLocalId = "c_rich",
            role = MessageRole.ASSISTANT.value,
            content = """
                Here is the summary:

                | Metric | Value |
                | --- | --- |
                | Latency | 12ms |
            """.trimIndent(),
            createdAtMs = 1_700_000_000_000L,
            reasoningText = "Checked the query plan and verified index usage.",
            reasoningDurationMs = 4_200L,
            agentLabel = "Build",
            inputTokens = 1_200L,
            outputTokens = 400L,
            costUsd = 0.0045,
        )

        var selectedVariant: String? = null
        var deletedMessageId: String? = null
        var executedCommandName: String? = null

        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = installedState,
                    runtimeHealth = readyHealth,
                    chatState = ChatScreenUiState(
                        activeChatId = "c_rich",
                        messages = listOf(assistantMsg),
                        activeModelDisplayLabel = "Claude Opus",
                        activeModelContextWindow = 200_000L,
                        activeModelVariants = listOf("low", "medium", "high"),
                        selectedReasoningVariant = selectedVariant,
                        sessionUsage = SessionUsageSummary(
                            inputTokens = 1_200L,
                            outputTokens = 400L,
                            totalCostUsd = 0.0045,
                            contextWindowTokens = 200_000L,
                        ),
                        availableCommands = listOf(
                            OpenCodeCommand(name = "review", description = "Review staged diff"),
                        ),
                        hasWebSearchTool = true,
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
                    onSelectReasoningVariant = { selectedVariant = it },
                    onDeleteMessage = { deletedMessageId = it },
                    onExecuteSlashCommand = { cmd, _ -> executedCommandName = cmd.name },
                )
            }
        }

        // Build/Chat toggle was removed from Home screen per user request
        composeRule.onNodeWithTag("chat_mode_switch").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_mode_build_button").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_mode_chat_button").assertDoesNotExist()

        // Usage chip opens real breakdown dialog
        composeRule.onNodeWithTag("chat_usage_chip").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("session_usage_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()

        // Thought block starts collapsed, expands to show real reasoning, then collapses
        composeRule.onNodeWithTag("thought_block_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("thought_block_toggle_content").assertDoesNotExist()
        composeRule.onNodeWithTag("thought_block_toggle").performClick()
        composeRule.onNodeWithTag("thought_block_toggle_content").assertIsDisplayed()
        composeRule.onNodeWithTag("thought_block_toggle").performClick()

        // Markdown table rendered
        composeRule.onNodeWithTag("markdown_table_1").assertIsDisplayed()

        // Web search globe shown only because hasWebSearchTool == true
        composeRule.onNodeWithTag("composer_web_search_button").assertIsDisplayed()

        // Thinking chip replaces '/' in bottom row, opens picker with real variants only, and updates level
        composeRule.onNodeWithTag("composer_slash_button").assertDoesNotExist()
        composeRule.onNodeWithTag("composer_thinking_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_variant_selector").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("thinking_level_picker").assertIsDisplayed()
        composeRule.onNodeWithTag("variant_option_high").performClick()
        assertEquals("high", selectedVariant)

        // Scroll the LazyColumn so the bottom assistant action row is visible in the compact test viewport
        composeRule.onNodeWithTag("chat_messages_list").performTouchInput { swipeUp() }

        // Assistant message actions: Copy, Share, Regenerate, More -> Select text & Delete
        composeRule.onNodeWithTag("copy_response_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("share_response_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("regenerate_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("more_response_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("more_action_select_text").performClick()
        composeRule.onNodeWithTag("select_message_text_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()

        composeRule.onNodeWithTag("more_response_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("more_action_delete_message").performClick()
        assertEquals("m_rich", deletedMessageId)
    }

    @Test
    fun item5_topBarSupportsRenameNewChatAndOverflowDelete() {
        val session = ChatSessionEntity(
            localId = "sess_1",
            openCodeSessionId = "oc_sess_1",
            title = "Initial chat title",
            createdAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_000_000L,
        )
        val msg = ChatMessageEntity(
            id = "u1",
            chatLocalId = "sess_1",
            role = MessageRole.USER.value,
            content = "Hello",
            createdAtMs = 1_700_000_000_000L,
        )
        var renamedTitle: String? = null
        var deletedSessionId: String? = null
        var newChatClicks = 0

        composeRule.setContent {
            InfinityCodeTheme {
                MainWorkspaceShell(
                    persistedState = installedState,
                    chatState = ChatScreenUiState(
                        activeChatId = session.localId,
                        activeSession = session,
                        messages = listOf(msg),
                    ),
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
                    runtimeHealth = readyHealth,
                    onRenameActiveChat = { _, newTitle -> renamedTitle = newTitle },
                    onDeleteActiveChat = { id -> deletedSessionId = id },
                )
            }
        }

        // Code Editor button preserved for existing tests + New Chat works
        composeRule.onNodeWithTag("home_open_editor_button").assertIsDisplayed()
        composeRule.onNodeWithTag("home_new_chat_button").assertIsDisplayed().performClick()
        assertEquals(1, newChatClicks)

        // Tap session title to rename
        composeRule.onNodeWithTag("home_session_title").performClick()
        composeRule.onNodeWithTag("rename_session_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("rename_session_input").performTextReplacement("Renamed session")
        composeRule.onNodeWithTag("rename_session_confirm_button").performClick()
        assertEquals("Renamed session", renamedTitle)

        // Overflow -> Commands opens slash command palette (moved from composer bottom row)
        composeRule.onNodeWithTag("home_chat_overflow_button").performClick()
        composeRule.onNodeWithTag("home_overflow_commands").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("slash_command_palette").assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()

        // Overflow -> Delete chat confirmation
        composeRule.onNodeWithTag("home_chat_overflow_button").performClick()
        composeRule.onNodeWithTag("home_overflow_delete").performClick()
        composeRule.onNodeWithTag("delete_session_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("delete_session_confirm_button").performClick()
        assertEquals("sess_1", deletedSessionId)
    }

    @Test
    fun item5_openCodeClientParsesReasoningUsageVariantsAndCommands() {
        val client = OpenCodeClient()

        val reasoningStart = client.parseSseEventJson(
            """{"type":"session.reasoning.started","properties":{"sessionID":"s1"}}""",
            targetSessionId = "s1",
        )
        assertTrue(reasoningStart is OpenCodeStreamEvent.ReasoningStarted)

        val reasoningDelta = client.parseSseEventJson(
            """{"type":"message.part.updated","properties":{"sessionID":"s1","delta":"thinking step","part":{"type":"reasoning","text":"thinking step"}}}""",
            targetSessionId = "s1",
        )
        assertTrue(reasoningDelta is OpenCodeStreamEvent.ReasoningDelta)
        assertEquals("thinking step", (reasoningDelta as OpenCodeStreamEvent.ReasoningDelta).delta)

        val usageEvent = client.parseSseEventJson(
            """{"type":"session.usage","properties":{"sessionID":"s1","cost":0.012,"tokens":{"input":500,"output":250,"reasoning":100,"cache":{"read":50}}}}""",
            targetSessionId = "s1",
        )
        assertTrue(usageEvent is OpenCodeStreamEvent.UsageUpdated)
        val usage = (usageEvent as OpenCodeStreamEvent.UsageUpdated).usage
        assertEquals(500L, usage.inputTokens)
        assertEquals(250L, usage.outputTokens)
        assertEquals(100L, usage.reasoningTokens)
        assertEquals(50L, usage.cacheReadTokens)
        assertEquals(0.012, usage.costUsd!!, 0.0001)

        val catalog = client.parseProviderCatalogJson(
            """
            {
              "all": [
                {
                  "id": "anthropic",
                  "name": "Anthropic",
                  "models": {
                    "claude-sonnet": {
                      "name": "Claude Sonnet",
                      "limit": {"context": 200000},
                      "variants": {"low": {}, "high": {}}
                    },
                    "claude-plain": {
                      "name": "Claude Plain"
                    }
                  }
                }
              ],
              "connected": ["anthropic"]
            }
            """.trimIndent(),
        )
        val sonnet = catalog.models.first { it.modelId == "claude-sonnet" }
        val plain = catalog.models.first { it.modelId == "claude-plain" }
        assertEquals(listOf("low", "high"), sonnet.variants)
        assertTrue("Plain model must have empty variants list", plain.variants.isEmpty())

        val commands = client.parseCommandsJson(
            """[{"name":"review","description":"Review changes"},{"name":"/test","description":"Run tests"}]""",
        )
        assertEquals(2, commands.size)
        assertEquals("review", commands[0].name)
        assertEquals("test", commands[1].name)
        assertFalse(client.parseCommandsJson("[]").isNotEmpty())
    }
}
