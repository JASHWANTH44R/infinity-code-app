package com.infinitycode

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.ChatRepository
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.MessageRole
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeCommand
import com.infinitycode.engine.OpenCodeStreamEvent
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.screens.MainWorkspaceShell
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.ModelCatalogUiState
import com.infinitycode.engine.OpenCodeFormField
import com.infinitycode.engine.OpenCodeFormOption
import com.infinitycode.ui.screens.PendingFormDialog
import com.infinitycode.viewmodel.FormAnswerValue
import com.infinitycode.viewmodel.PendingForm
import com.infinitycode.viewmodel.PendingPermission
import com.infinitycode.viewmodel.ProjectsUiState
import com.infinitycode.viewmodel.SettingsUiState
import com.infinitycode.viewmodel.TerminalUiState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelThinkingAndStatusLineTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: InfinityDatabase
    private lateinit var repo: ChatRepository

    private val readyHealth = RuntimeHealthState(
        isServiceRunning = true,
        isServerAlive = true,
        lifecyclePhase = OpenCodeLifecyclePhase.READY,
    )

    private val installedState = PersistedInstallState(
        linuxInstalled = true,
        linuxPrettyName = "Ubuntu 24.04.5 LTS",
        openCodeInstalled = true,
        openCodeVersion = "2.4.5",
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, InfinityDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = ChatRepository(db.chatDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun thinkingChip_replacesSlashButton_listsOnlyRealVariants_respects48dpTouchTarget_andLargeFontLightAndDark() {
        var currentVariant by mutableStateOf<String?>(null)
        var currentTheme by mutableStateOf(AppThemeMode.DARK)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.5f)) {
                InfinityCodeTheme(themeMode = currentTheme) {
                    HomeChatScreen(
                        persistedState = installedState,
                        runtimeHealth = readyHealth,
                        chatState = ChatScreenUiState(
                            activeModelDisplayLabel = "Anthropic · Claude Opus",
                            activeModelIsFree = false,
                            activeModelVariants = listOf("off", "low", "medium", "high"),
                            selectedReasoningVariant = currentVariant,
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
                        onSelectReasoningVariant = { currentVariant = it },
                    )
                }
            }
        }

        // "/" button is gone; Thinking chip sits in bottom row with Default level
        composeRule.onNodeWithTag("composer_slash_button").assertDoesNotExist()
        composeRule.onNodeWithTag("composer_thinking_chip").assertIsDisplayed()
        composeRule.onNodeWithText("Thinking: Default").assertIsDisplayed()

        // Verify touch target >= 48dp and horizontal alignment inside bottom row
        val chipBounds = composeRule.onNodeWithTag("composer_thinking_chip").getBoundsInRoot()
        assertTrue("Thinking chip width (${chipBounds.width}) >= 48dp", chipBounds.width >= 47.9.dp)
        assertTrue("Thinking chip height (${chipBounds.height}) >= 48dp", chipBounds.height >= 47.9.dp)

        // The compact layout keeps the Thinking chip in the scrollable context row (alongside the
        // mode, permission and project chips) so it never squeezes the model chip on narrow phones.
        val contextRowBounds = composeRule.onNodeWithTag("composer_context_chip_row").getUnclippedBoundsInRoot()
        assertTrue(
            "Thinking chip sits inside the composer context row",
            chipBounds.top >= contextRowBounds.top - 1.dp &&
                chipBounds.bottom <= contextRowBounds.bottom + 1.dp,
        )

        // Open picker: lists Default + real variants only (no invented extra variant)
        composeRule.onNodeWithTag("composer_thinking_chip").performClick()
        composeRule.onNodeWithTag("thinking_level_picker").assertIsDisplayed()
        composeRule.onNodeWithTag("variant_option_default").assertIsDisplayed()
        composeRule.onNodeWithTag("variant_option_off").assertIsDisplayed()
        composeRule.onNodeWithTag("variant_option_low").assertIsDisplayed()
        composeRule.onNodeWithTag("variant_option_medium").assertIsDisplayed()
        composeRule.onNodeWithTag("variant_option_high").assertIsDisplayed()
        composeRule.onNodeWithTag("variant_option_max").assertDoesNotExist()

        composeRule.onNodeWithTag("variant_option_high").performClick()
        composeRule.waitForIdle()
        assertEquals("high", currentVariant)
        composeRule.onNodeWithText("Thinking: High").assertIsDisplayed()

        // Also check Light theme at 1.5x font scale
        currentTheme = AppThemeMode.LIGHT
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("composer_thinking_chip").assertIsDisplayed()
        composeRule.onNodeWithText("Thinking: High").assertIsDisplayed()
    }

    @Test
    fun thinkingChip_hidesWhenActiveModelHasNoVariants_andThoughtBlockStillToggles() {
        val msgWithThought = ChatMessageEntity(
            id = "m_thought",
            chatLocalId = "c_no_variants",
            role = MessageRole.ASSISTANT.value,
            content = "Answer body.",
            createdAtMs = 1_700_000_000_000L,
            reasoningText = "Streamed reasoning trace.",
            reasoningDurationMs = 1_500L,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = installedState,
                    runtimeHealth = readyHealth,
                    chatState = ChatScreenUiState(
                        activeChatId = "c_no_variants",
                        messages = listOf(msgWithThought),
                        activeModelDisplayLabel = "Plain Model",
                        activeModelVariants = emptyList(),
                        selectedReasoningVariant = null,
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

        // Chip is hidden rather than showing a disabled button
        composeRule.onNodeWithTag("composer_thinking_chip").assertDoesNotExist()
        composeRule.onNodeWithTag("composer_variant_selector").assertDoesNotExist()
        composeRule.onNodeWithTag("composer_slash_button").assertDoesNotExist()

        // Existing Thought block behavior remains untouched
        composeRule.onNodeWithTag("thought_block_toggle").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("thought_block_toggle_content").assertIsDisplayed()
    }

    @Test
    fun overflowMenu_commandsEntryOpensSlashCommandsAndExecutesCommand() {
        var executedCmd: OpenCodeCommand? = null

        composeRule.setContent {
            InfinityCodeTheme {
                MainWorkspaceShell(
                    persistedState = installedState,
                    runtimeHealth = readyHealth,
                    chatState = ChatScreenUiState(
                        availableCommands = listOf(
                            OpenCodeCommand(name = "init", description = "Initialize repository"),
                            OpenCodeCommand(name = "review", description = "Review staged diff"),
                            OpenCodeCommand(name = "goal", description = "Track goal"),
                            OpenCodeCommand(name = "automation", description = "Automation status"),
                        ),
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
                    onExecuteSlashCommand = { cmd, _ -> executedCmd = cmd },
                )
            }
        }

        composeRule.onNodeWithTag("composer_slash_button").assertDoesNotExist()
        composeRule.onNodeWithTag("home_chat_overflow_button").performClick()
        composeRule.onNodeWithTag("home_overflow_commands").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("slash_command_palette").assertIsDisplayed()
        composeRule.onNodeWithTag("slash_command_item_init").assertIsDisplayed()
        composeRule.onNodeWithTag("slash_command_item_review").assertIsDisplayed()
        composeRule.onNodeWithTag("slash_command_item_goal").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("slash_command_item_automation").performScrollTo().assertIsDisplayed().performClick()
        assertEquals("automation", executedCmd?.name)
    }

    @Test
    fun reasoningVariant_persistsPerChat_survivesRestart_andCarriesIntoForks() = runBlocking {
        val dbName = "thinking_persist_${System.nanoTime()}.db"
        context.deleteDatabase(dbName)
        try {
            val db1 = Room.databaseBuilder(context, InfinityDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            val repo1 = ChatRepository(db1.chatDao())

            val chatA = repo1.createSession(
                openCodeSessionId = "oc_a",
                title = "Chat A",
                reasoningVariant = "high",
                nowMs = 1_000L,
            )
            val chatB = repo1.createSession(
                openCodeSessionId = "oc_b",
                title = "Chat B",
                reasoningVariant = "low",
                nowMs = 2_000L,
            )
            repo1.appendMessage(chatA.localId, MessageRole.USER, "Hello A", nowMs = 1_010L)

            val forkOfA = repo1.forkSession(
                sourceLocalId = chatA.localId,
                newOpenCodeSessionId = "oc_a_fork",
                nowMs = 3_000L,
            )!!
            assertEquals("high", forkOfA.reasoningVariant)

            // Update Chat B independently and ensure Chat A is unaffected
            repo1.setReasoningVariant(chatB.localId, "medium", nowMs = 4_000L)
            db1.close()

            val db2 = Room.databaseBuilder(context, InfinityDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            try {
                val repo2 = ChatRepository(db2.chatDao())
                assertEquals("high", repo2.getSession(chatA.localId)?.reasoningVariant)
                assertEquals("medium", repo2.getSession(chatB.localId)?.reasoningVariant)
                assertEquals("high", repo2.getSession(forkOfA.localId)?.reasoningVariant)

                // Clearing back to Default (null)
                repo2.setReasoningVariant(chatA.localId, null, nowMs = 5_000L)
                assertNull(repo2.getSession(chatA.localId)?.reasoningVariant)
            } finally {
                db2.close()
            }
        } finally {
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun openCodeClient_sendsVariantParameterInPromptPayload_andOmitsWhenDefault() = runBlocking {
        val recordedBodies = java.util.Collections.synchronizedList(mutableListOf<String>())
        val promptLatchRef = java.util.concurrent.atomic.AtomicReference(java.util.concurrent.CountDownLatch(1))
        val executor = java.util.concurrent.Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        server.createContext("/api/event") { exchange ->
            val latch = promptLatchRef.get()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0L)
            exchange.responseBody.use { out ->
                out.write("data: {\"type\":\"server.connected\",\"data\":{\"stream\":\"ok\"}}\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
                latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                out.write("data: {\"type\":\"session.text.delta\",\"data\":{\"sessionID\":\"ses_1\",\"delta\":\"Hi\",\"assistantMessageID\":\"am_1\",\"ordinal\":1}}\n\n".toByteArray(Charsets.UTF_8))
                out.write("data: {\"type\":\"session.idle\",\"data\":{\"sessionID\":\"ses_1\"}}\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
        server.createContext("/api/session/ses_1/prompt") { exchange ->
            val body = exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
            recordedBodies.add(body)
            val respBytes = "{}".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, respBytes.size.toLong())
            exchange.responseBody.use { it.write(respBytes) }
            promptLatchRef.get().countDown()
        }
        server.start()
        try {
            val port = server.address.port
            val client = OpenCodeClient()
            val highEvents = client.streamPrompt(
                sessionId = "ses_1",
                promptText = "Analyze this bug",
                variant = "high",
                port = port,
            ).toList()
            assertTrue(highEvents.any { it is OpenCodeStreamEvent.TextDelta })

            promptLatchRef.set(java.util.concurrent.CountDownLatch(1))
            val defaultEvents = client.streamPrompt(
                sessionId = "ses_1",
                promptText = "Analyze again",
                variant = null,
                port = port,
            ).toList()
            assertTrue(defaultEvents.any { it is OpenCodeStreamEvent.TextDelta })

            assertEquals(2, recordedBodies.size)
            val firstPayload = JSONObject(recordedBodies[0])
            assertEquals("Analyze this bug", firstPayload.getString("text"))
            assertEquals("high", firstPayload.getString("variant"))

            val secondPayload = JSONObject(recordedBodies[1])
            assertEquals("Analyze again", secondPayload.getString("text"))
            assertFalse("Default/null variant should omit 'variant' field", secondPayload.has("variant"))
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun streamPrompt_reconnectsAfterDroppedEventStreamAndStillCompletes() = runBlocking {
        val eventConnections = java.util.concurrent.atomic.AtomicInteger(0)
        val promptLatch = java.util.concurrent.CountDownLatch(1)
        val executor = java.util.concurrent.Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        server.createContext("/api/event") { exchange ->
            val connection = eventConnections.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0L)
            exchange.responseBody.use { out ->
                out.write("data: {\"type\":\"server.connected\",\"data\":{\"stream\":\"ok\"}}\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
                if (connection == 1) {
                    // Drop the first stream after the prompt lands, with no terminal event:
                    // the client must reconnect and still deliver the turn's completion.
                    promptLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                } else {
                    out.write("data: {\"type\":\"session.text.delta\",\"data\":{\"sessionID\":\"ses_1\",\"delta\":\"Hi\",\"assistantMessageID\":\"am_1\",\"ordinal\":0}}\n\n".toByteArray(Charsets.UTF_8))
                    out.write("data: {\"type\":\"session.execution.succeeded\",\"data\":{\"sessionID\":\"ses_1\"}}\n\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }
        server.createContext("/api/session/ses_1/prompt") { exchange ->
            exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
            val respBytes = "{}".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, respBytes.size.toLong())
            exchange.responseBody.use { it.write(respBytes) }
            promptLatch.countDown()
        }
        server.start()
        try {
            val port = server.address.port
            val client = OpenCodeClient()
            val events = client.streamPrompt(
                sessionId = "ses_1",
                promptText = "hello",
                port = port,
            ).toList()
            assertTrue(events.any { it is OpenCodeStreamEvent.TextDelta })
            assertTrue(events.any { it is OpenCodeStreamEvent.Completed })
            assertTrue(eventConnections.get() >= 2)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun persistedToolCards_renderInAssistantMessage() {
        val toolsJson = """[{"id":"call_1","name":"bash","status":"SUCCESS","input":"{\"command\":\"ls\"}","output":"file.txt"}]"""
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                HomeChatScreen(
                    persistedState = installedState,
                    runtimeHealth = readyHealth,
                    chatState = ChatScreenUiState(
                        activeChatId = "chat_active",
                        messages = listOf(
                            ChatMessageEntity(
                                id = "m_user",
                                chatLocalId = "chat_active",
                                role = MessageRole.USER.value,
                                content = "list files",
                                createdAtMs = 1_000L,
                            ),
                            ChatMessageEntity(
                                id = "m_asst",
                                chatLocalId = "chat_active",
                                role = MessageRole.ASSISTANT.value,
                                content = "Here are your files.",
                                createdAtMs = 2_000L,
                                toolsJson = toolsJson,
                            ),
                        ),
                        activeModelDisplayLabel = "OpenCode · big-pickle",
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

        composeRule.onNodeWithTag("tool_card_call_1").assertIsDisplayed()
        composeRule.onNodeWithText("bash").assertIsDisplayed()
        composeRule.onNodeWithText("Done").assertIsDisplayed()
    }

    @Test
    fun chatPagination_latestWindowAndOlderPage() = runBlocking {
        val session = repo.createSession(
            openCodeSessionId = "oc_page",
            title = "Paging",
            nowMs = 1_000L,
        )
        for (i in 0 until 250) {
            repo.appendMessage(
                chatLocalId = session.localId,
                role = if (i % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
                content = "m$i",
                nowMs = 2_000L + i,
            )
        }

        val latest = repo.observeLatestMessages(session.localId, 200).first()
        assertEquals(200, latest.size)
        assertEquals("m50", latest.first().content)
        assertEquals("m249", latest.last().content)

        val older = repo.getOlderMessages(session.localId, latest.first().createdAtMs, 200)
        assertEquals(50, older.size)
        assertEquals("m0", older.first().content)
        assertEquals("m49", older.last().content)
    }

    @Test
    fun checkpointsDialog_listsRestoresAndPreviews() {
        var state by mutableStateOf(
            ChatScreenUiState(
                activeChatId = "chat_active",
                checkpoints = listOf(
                    com.infinitycode.viewmodel.CheckpointUiState(
                        id = "cp_1",
                        createdAtMs = 1_700_000_000_000L,
                        promptPreview = "fix the login bug",
                    ),
                ),
                activeModelDisplayLabel = "OpenCode · big-pickle",
            ),
        )
        var previewedId: String? = null
        var restoredId: String? = null

        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                HomeChatScreen(
                    persistedState = installedState,
                    runtimeHealth = readyHealth,
                    chatState = state,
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
                    onPreviewCheckpoint = { id ->
                        previewedId = id
                        state = state.copy(
                            checkpointPreview = com.infinitycode.viewmodel.CheckpointPreviewUiState(
                                checkpointId = id,
                                modified = listOf("src/Main.kt"),
                                deleted = listOf("docs/old.md"),
                            ),
                        )
                    },
                    onRestoreCheckpoint = { restoredId = it },
                    onDismissCheckpointPreview = { state = state.copy(checkpointPreview = null) },
                )
            }
        }

        composeRule.onNodeWithTag("chat_checkpoints_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_checkpoints_button").performClick()
        composeRule.onNodeWithTag("checkpoint_item_cp_1").assertIsDisplayed()
        composeRule.onNodeWithText("fix the login bug").assertIsDisplayed()

        composeRule.onNodeWithTag("checkpoint_restore_cp_1").performClick()
        assertEquals("cp_1", previewedId)
        composeRule.onNodeWithTag("checkpoint_preview_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Modified (1):").assertIsDisplayed()
        composeRule.onNodeWithText("• src/Main.kt").assertIsDisplayed()

        composeRule.onNodeWithTag("checkpoint_restore_confirm").performClick()
        assertEquals("cp_1", restoredId)
    }

    @Test
    fun pendingFormDialog_optionAndBooleanAnswersSubmitTypedValues() {
        var submitted: Map<String, FormAnswerValue>? = null
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                PendingFormDialog(
                    form = PendingForm(
                        formId = "form_1",
                        sessionId = "ses_1",
                        title = "Pick a color",
                        fields = listOf(
                            OpenCodeFormField(
                                key = "color",
                                title = "Color",
                                type = "string",
                                required = true,
                                options = listOf(
                                    OpenCodeFormOption("red", "Red"),
                                    OpenCodeFormOption("blue", "Blue"),
                                ),
                            ),
                            OpenCodeFormField(key = "confirm", title = "Confirm", type = "boolean"),
                        ),
                    ),
                    onSubmit = { submitted = it },
                    onCancel = {},
                )
            }
        }

        composeRule.onNodeWithTag("pending_form_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("form_field_color_red").performClick()
        composeRule.onNodeWithTag("form_field_confirm").performClick()
        composeRule.onNodeWithTag("form_submit_button").performClick()

        assertEquals(FormAnswerValue.Text("red"), submitted?.get("color"))
        assertEquals(FormAnswerValue.Bool(true), submitted?.get("confirm"))
    }

    @Test
    fun pendingPermissionBanner_showsRequestAndButtonsReplyWithDecision() {
        val replies = mutableListOf<String>()

        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.DARK) {
                HomeChatScreen(
                    persistedState = installedState,
                    runtimeHealth = readyHealth,
                    chatState = ChatScreenUiState(
                        activeChatId = "chat_active",
                        isStreaming = true,
                        streamingStatus = "Waiting for your approval…",
                        pendingPermission = PendingPermission(
                            requestId = "per_1",
                            sessionId = "ses_1",
                            action = "shell",
                            resources = listOf("rm -rf /tmp/build-cache"),
                        ),
                        activeModelDisplayLabel = "OpenCode · big-pickle",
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
                    onPermissionReply = { replies += it },
                )
            }
        }

        composeRule.onNodeWithTag("pending_permission_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Approval needed").assertIsDisplayed()
        composeRule.onNodeWithText("shell: rm -rf /tmp/build-cache").assertIsDisplayed()

        composeRule.onNodeWithTag("permission_deny_button").performClick()
        composeRule.onNodeWithTag("permission_allow_once_button").performClick()
        composeRule.onNodeWithTag("permission_always_button").performClick()
        assertEquals(listOf("reject", "once", "always"), replies)
    }

    @Test
    fun statusLine_showsOnEmptyHome_hidesOnceChatHasMessages_reappearsOnEmptyReturn_andShowsCompactBannerWhenUnhealthy() {
        var chatMessages by mutableStateOf<List<ChatMessageEntity>>(emptyList())
        var health by mutableStateOf(readyHealth)
        var theme by mutableStateOf(AppThemeMode.DARK)
        var retryClicks = 0
        var repairClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.4f)) {
                InfinityCodeTheme(themeMode = theme) {
                    HomeChatScreen(
                        persistedState = installedState,
                        runtimeHealth = health,
                        chatState = ChatScreenUiState(
                            activeChatId = if (chatMessages.isEmpty()) null else "chat_active",
                            messages = chatMessages,
                            activeModelDisplayLabel = "OpenCode · big-pickle",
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
                        onStartOpenCodeServer = { retryClicks++ },
                        onRepairOpenCode = { repairClicks++ },
                        onSend = {},
                        onStop = {},
                        onRetry = {},
                        onRegenerate = {},
                        onContinueInNewSession = {},
                    )
                }
            }
        }

        // 1. Empty Home screen -> full status line visible, no compact mid-chat banner
        composeRule.onNodeWithTag("home_status_line").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_opencode_status_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("composer_provider_selector").assertIsDisplayed()

        // 2. Message sent / conversation active & healthy -> full status line hidden, model chip stays
        chatMessages = listOf(
            ChatMessageEntity(
                id = "u1",
                chatLocalId = "chat_active",
                role = MessageRole.USER.value,
                content = "Build a CLI tool",
                createdAtMs = 1_000L,
            ),
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_status_line").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_opencode_status_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("composer_provider_selector").assertIsDisplayed()

        // 3. OpenCode becomes FAILED mid-conversation -> compact inline banner appears with Retry & Repair
        health = RuntimeHealthState(
            isServiceRunning = true,
            isServerAlive = false,
            lifecyclePhase = OpenCodeLifecyclePhase.FAILED,
            lastError = "Process exited with code 137",
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_status_line").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_opencode_status_banner").assertIsDisplayed()
        composeRule.onNodeWithText("OpenCode error — Process exited with code 137", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("status_retry_opencode_button").performClick()
        composeRule.onNodeWithTag("status_repair_opencode_button").performClick()
        assertEquals(1, retryClicks)
        assertEquals(1, repairClicks)

        // 4. OpenCode STOPPED mid-conversation in Light theme -> compact inline banner with Start action
        theme = AppThemeMode.LIGHT
        health = RuntimeHealthState(
            isServiceRunning = false,
            isServerAlive = false,
            lifecyclePhase = OpenCodeLifecyclePhase.STOPPED,
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_status_line").assertDoesNotExist()
        composeRule.onNodeWithTag("chat_opencode_status_banner").assertIsDisplayed()
        composeRule.onNodeWithText("OpenCode stopped", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("status_retry_opencode_button").performClick()
        assertEquals(2, retryClicks)

        // 5. Return to Home with no active chat & healthy OpenCode -> full status line reappears cleanly
        health = readyHealth
        chatMessages = emptyList()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_status_line").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_opencode_status_banner").assertDoesNotExist()
    }
}
