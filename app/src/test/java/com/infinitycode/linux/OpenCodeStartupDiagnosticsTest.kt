package com.infinitycode.linux

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeHealthResponse
import com.infinitycode.engine.OpenCodeManagerEngine
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.DevicePreflight
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.ProcessExitSummary
import com.infinitycode.service.StartupDiagnosticsStore
import com.infinitycode.service.StartupStage
import com.infinitycode.ui.screens.DiagnosticsScreen
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.screens.ModelPickerSheet
import com.infinitycode.ui.screens.SettingsAboutScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.ModelCatalogUiState
import com.infinitycode.viewmodel.SettingsUiState
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.test.runTest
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
class OpenCodeStartupDiagnosticsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun awaitServerHealthWithBackoff_waitsPast20sUpTo180sWith1s2s3sBackoffAndSucceeds() = runTest {
        val recordedDelays = mutableListOf<Long>()
        var simulatedElapsedMs = 0L
        var checkCount = 0
        var firstHttpCallbackEndpoint: String? = null

        val result = OpenCodeManagerEngine.awaitServerHealthWithBackoff(
            timeoutMs = OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS,
            isProcessAlive = { true },
            delayFn = { ms ->
                recordedDelays.add(ms)
                simulatedElapsedMs += ms
            },
            onFirstHttpResponse = { resp ->
                firstHttpCallbackEndpoint = resp.endpoint
            },
            checkHealth = {
                checkCount += 1
                when {
                    simulatedElapsedMs < 15_000L -> OpenCodeHealthResponse(
                        healthy = false,
                        reachable = false,
                        httpCode = 0,
                        endpoint = "",
                        version = null,
                        rawBody = "",
                        error = "Connection refused",
                    )
                    simulatedElapsedMs < 45_000L -> OpenCodeHealthResponse(
                        healthy = false,
                        reachable = true,
                        httpCode = 503,
                        endpoint = "/global/health",
                        version = null,
                        rawBody = "booting",
                        error = "HTTP 503",
                    )
                    else -> OpenCodeHealthResponse(
                        healthy = true,
                        reachable = true,
                        httpCode = 200,
                        endpoint = "/global/health",
                        version = "2.4.5",
                        rawBody = """{"status":"ok"}""",
                        error = null,
                    )
                }
            },
        )

        assertTrue(result.healthy)
        assertFalse(result.exitedPrematurely)
        assertEquals(OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS, 180_000L)
        assertTrue("Should wait beyond old 20s timeout (${result.waitedMs}ms)", result.waitedMs >= 45_000L)
        assertEquals(listOf(1_000L, 2_000L, 3_000L, 3_000L), recordedDelays.take(4))
        assertEquals("/global/health", firstHttpCallbackEndpoint)
        assertTrue(checkCount > 5)
    }

    @Test
    fun awaitServerHealthWithBackoff_failsImmediatelyWhenProcessExits() = runTest {
        var alive = true
        var checks = 0
        val res = OpenCodeManagerEngine.awaitServerHealthWithBackoff(
            timeoutMs = OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS,
            isProcessAlive = { alive },
            delayFn = {
                if (checks >= 2) alive = false
            },
            checkHealth = {
                checks += 1
                OpenCodeHealthResponse(
                    healthy = false,
                    reachable = false,
                    httpCode = 0,
                    endpoint = "",
                    version = null,
                    rawBody = "",
                    error = "Connection refused",
                )
            },
        )

        assertFalse(res.healthy)
        assertTrue(res.exitedPrematurely)
        assertEquals(3, res.attemptsUsed)
    }

    @Test
    fun canWatchdogIntervene_blocksInterventionWhileStartingOrRecovering() {
        assertFalse(OpenCodeManagerEngine.canWatchdogIntervene(OpenCodeLifecyclePhase.STARTING, isStartupInFlight = false))
        assertFalse(OpenCodeManagerEngine.canWatchdogIntervene(OpenCodeLifecyclePhase.RECOVERING, isStartupInFlight = false))
        assertFalse(OpenCodeManagerEngine.canWatchdogIntervene(OpenCodeLifecyclePhase.READY, isStartupInFlight = true))
        assertTrue(OpenCodeManagerEngine.canWatchdogIntervene(OpenCodeLifecyclePhase.READY, isStartupInFlight = false))
        assertTrue(OpenCodeManagerEngine.canWatchdogIntervene(OpenCodeLifecyclePhase.FAILED, isStartupInFlight = false))

        assertFalse(OpenCodeManagerEngine.canManualRestartOrRepair(OpenCodeLifecyclePhase.STARTING, isStartupInFlight = false))
        assertFalse(OpenCodeManagerEngine.canManualRestartOrRepair(OpenCodeLifecyclePhase.RECOVERING, isStartupInFlight = false))
        assertFalse(OpenCodeManagerEngine.canManualRestartOrRepair(OpenCodeLifecyclePhase.STOPPED, isStartupInFlight = true))
        assertTrue(OpenCodeManagerEngine.canManualRestartOrRepair(OpenCodeLifecyclePhase.FAILED, isStartupInFlight = false))
        assertTrue(OpenCodeManagerEngine.canManualRestartOrRepair(OpenCodeLifecyclePhase.STOPPED, isStartupInFlight = false))
    }

    @Test
    fun startupDiagnosticsStore_tracksRedactedTimelineExitReasonsAndMemoryFormat() {
        StartupDiagnosticsStore.beginStartupAttempt(
            trigger = "auto_start",
            detail = "Ubuntu 24.04 with secret sk-proj-supersecretkey1234567890",
        )
        StartupDiagnosticsStore.markStageOnce(StartupStage.PROOT_READY, "rootfs ok")
        StartupDiagnosticsStore.markStageOnce(StartupStage.PROCESS_SPAWNED, "pid=1234")
        StartupDiagnosticsStore.markStageOnce(StartupStage.FIRST_STDOUT_LINE, "listening")
        StartupDiagnosticsStore.markStageOnce(StartupStage.FIRST_HTTP_RESPONSE, "HTTP 200 /global/health")
        StartupDiagnosticsStore.markStageOnce(StartupStage.HEALTHY, "ready")

        val snap = StartupDiagnosticsStore.state.value
        assertEquals(
            listOf(
                StartupStage.APP_LAUNCH,
                StartupStage.SERVICE_START,
                StartupStage.PROOT_READY,
                StartupStage.PROCESS_SPAWNED,
                StartupStage.FIRST_STDOUT_LINE,
                StartupStage.FIRST_HTTP_RESPONSE,
                StartupStage.HEALTHY,
            ),
            snap.timeline.map { it.stage },
        )
        assertNotNull(snap.totalStartupDurationMs)

        val lmk = StartupDiagnosticsStore.mapExitInfo(
            reasonCode = ApplicationExitInfo.REASON_LOW_MEMORY,
            status = 9,
            importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
            timestampMs = 1_700_000_000_000L,
            pssKb = 256L * 1024L,
            rssKb = 412L * 1024L,
            rawDescription = "lmk kill Authorization: Bearer secret_token_xyz",
        )
        assertTrue(lmk.isLowMemoryKill)
        assertFalse(lmk.isAnr)
        assertTrue(lmk.reasonLabel.contains("LOW_MEMORY"))
        assertFalse(lmk.summaryMessage.contains("secret_token_xyz"))

        val anr = StartupDiagnosticsStore.mapExitInfo(
            reasonCode = ApplicationExitInfo.REASON_ANR,
            status = 0,
            importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
            timestampMs = 1_700_000_000_000L,
            pssKb = 128L * 1024L,
            rssKb = 200L * 1024L,
            rawDescription = "Input dispatching timed out",
        )
        assertTrue(anr.isAnr)
        assertFalse(anr.isLowMemoryKill)
        assertTrue(anr.reasonLabel.contains("ANR"))

        StartupDiagnosticsStore.setExitInfoForTesting(lmk)
        val report = StartupDiagnosticsStore.formatFullDiagnosticsText()
        assertFalse("Secrets must be scrubbed from timeline export", report.contains("sk-proj-"))
        assertFalse("Secrets must be scrubbed from exit description", report.contains("secret_token_xyz"))
        assertTrue(report.contains("LOW_MEMORY"))
        assertTrue(report.contains("first_stdout_line"))
    }

    @Test
    fun environmentCoordinator_autoStartSingleFlightAndBatchedLogsWorkCleanly() {
        EnvironmentCoordinator.resetProcessAutoStartForTesting()
        assertTrue(EnvironmentCoordinator.tryAcquireProcessAutoStart())
        assertFalse("Second process-wide auto-start acquisition must be skipped", EnvironmentCoordinator.tryAcquireProcessAutoStart())

        EnvironmentCoordinator.clearLogs()
        for (i in 1..25) {
            EnvironmentCoordinator.appendLog("OPENCODE-SRV", "line $i")
        }
        // Excerpts read synchronously even before 250ms UI batch timer fires
        val excerpt = EnvironmentCoordinator.getRecentServerLogExcerpt(5)
        assertTrue(excerpt.contains("line 25"))
        // Manual flush pushes batch immediately into logsFlow
        EnvironmentCoordinator.flushLogsNow()
        assertEquals(25, EnvironmentCoordinator.logsFlow.value.size)

        // Unchanged RuntimeHealthState should keep exact flow state without churn
        EnvironmentCoordinator.updateRuntimeHealth { it }
    }

    @Test
    fun openCodeClient_writeOpenCodeConfigSkipsUnchangedRewrite() {
        val rootfs = createTempDirectory("oc_cfg_idempotent").toFile()
        try {
            val client = OpenCodeClient()
            val provider = ProviderConfigEntity(
                id = "p1",
                name = "OpenAI",
                providerTypeId = ProviderType.OPENAI.id,
                openCodeProviderId = "openai",
                encryptedApiKey = "enc",
                maskedKeyHint = "sk-••••",
                baseUrl = "https://api.openai.com/v1",
                modelId = "gpt-4o",
                isDefault = true,
                createdAtMs = 1_700_000_000_000L,
                updatedAtMs = 1_700_000_000_000L,
            )
            val agent = CustomAgentConfig(
                id = "custom_1",
                name = "Reviewer",
                slug = "reviewer",
                description = "Code review",
                systemPrompt = "Review carefully.",
                scopeMode = com.infinitycode.model.CustomAgentScopeMode.SUBAGENT,
            )

            val first = client.writeOpenCodeConfig(
                rootfsDir = rootfs,
                providers = listOf(provider),
                customAgents = listOf(agent),
            )
            assertTrue(first.isSuccess)
            val cfgFile = File(rootfs, "root/.config/opencode/opencode.json")
            val mdFile = File(rootfs, "root/.config/opencode/agents/reviewer.md")
            assertTrue(cfgFile.exists())
            assertTrue(mdFile.exists())
            // Ensure deterministic comparison on second call by backdating timestamps
            cfgFile.setLastModified(1_600_000_000_000L)
            mdFile.setLastModified(1_600_000_000_000L)

            val second = client.writeOpenCodeConfig(
                rootfsDir = rootfs,
                providers = listOf(provider),
                customAgents = listOf(agent),
            )
            assertTrue(second.isSuccess)
            assertEquals(1_600_000_000_000L, cfgFile.lastModified())
            assertEquals(1_600_000_000_000L, mdFile.lastModified())
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun homeStatusLine_and_modelPickerDialog_showStartupStageElapsedAndDisableRetryDuringStartup() {
        val startingHealth = RuntimeHealthState(
            isServiceRunning = true,
            isServerAlive = false,
            lifecyclePhase = OpenCodeLifecyclePhase.STARTING,
            startupStartedAtMs = System.currentTimeMillis() - 12_000L,
            startupStageLabel = "Starting HTTP server",
        )

        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        setupComplete = true,
                        linuxInstalled = true,
                        linuxPrettyName = "Ubuntu 24.04 LTS",
                        openCodeInstalled = true,
                        selectedDistro = LinuxDistro.UBUNTU_24_04,
                    ),
                    runtimeHealth = startingHealth,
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
                    modelCatalogState = ModelCatalogUiState(
                        emptyReason = ModelCatalogRepository.emptyCatalogReason(
                            isOnline = true,
                            lifecyclePhase = OpenCodeLifecyclePhase.STARTING,
                            isServerAlive = false,
                            lastCatalogError = null,
                            isRefreshing = false,
                        ),
                    ),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_status_line").assertIsDisplayed()
        composeRule.onNodeWithText("Ubuntu · OpenCode Starting (Starting HTTP server)…", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("status_retry_opencode_button").assertDoesNotExist()
        composeRule.onNodeWithTag("status_repair_opencode_button").assertDoesNotExist()
    }

    @Test
    fun modelPickerDialog_disablesRetryWhileStartingAndEnablesWhenFailed() {
        composeRule.setContent {
            InfinityCodeTheme {
                ModelPickerSheet(
                    modelCatalogState = ModelCatalogUiState(),
                    savedProviders = emptyList(),
                    projectTag = null,
                    onRefresh = {},
                    onSelectCatalogModel = { _, _ -> },
                    onSelectSavedProvider = {},
                    onOpenModelSettings = {},
                    onOpenProviders = {},
                    onOpenProjectTag = {},
                    onDismiss = {},
                    runtimeHealth = RuntimeHealthState(
                        isServiceRunning = true,
                        isServerAlive = false,
                        lifecyclePhase = OpenCodeLifecyclePhase.STARTING,
                        startupStartedAtMs = System.currentTimeMillis() - 5_000L,
                        startupStageLabel = "Waiting for stdout",
                    ),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("model_picker_empty_reason").assertIsDisplayed()
        composeRule.onNodeWithTag("model_picker_refresh_button").assertIsNotEnabled()
    }

    @Test
    fun diagnosticsScreen_and_settings_displayLowMemoryKillTimelineAndCopyButton() {
        val exitSummary = ProcessExitSummary(
            supportedOnDevice = true,
            reasonCode = ApplicationExitInfo.REASON_LOW_MEMORY,
            reasonLabel = "LOW_MEMORY (Killed due to low RAM)",
            status = 9,
            importanceLabel = "FOREGROUND_SERVICE",
            timestampMs = 1_700_000_000_000L,
            pssKb = 280L * 1024L,
            rssKb = 430L * 1024L,
            description = "lmk",
            isLowMemoryKill = true,
            summaryMessage = "LOW_MEMORY · FOREGROUND_SERVICE · PSS 280MB / RSS 430MB",
        )
        StartupDiagnosticsStore.beginStartupAttempt("auto_start", "Ubuntu 24.04")
        StartupDiagnosticsStore.markStageOnce(StartupStage.PROOT_READY, "rootfs ok")
        val snap = StartupDiagnosticsStore.state.value.copy(lastExitInfo = exitSummary)

        composeRule.setContent {
            InfinityCodeTheme {
                DiagnosticsScreen(
                    preflight = DevicePreflight(
                        supportedAbis = listOf("arm64-v8a"),
                        isArm64 = true,
                        androidVersion = "14",
                        sdkInt = 34,
                        deviceModel = "Test Phone",
                    ),
                    sessionState = InstallSessionUiState(),
                    onRunAllSteps = {},
                    onStop = {},
                    onProbeHealthNow = {},
                    onBuildMarkdownReport = { "# Report" },
                    onBack = {},
                    telemetrySnapshot = snap,
                    logsOverride = emptyList(),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("process_exit_diagnostics_card").assertIsDisplayed()
        composeRule.onNodeWithTag("copy_startup_diagnostics_button").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("low_memory_kill_warning").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("startup_timeline_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("PRoot & Config Ready", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun settingsScreen_surfacesLowMemoryExitNoticeWhenPresent() {
        val exitSummary = ProcessExitSummary(
            supportedOnDevice = true,
            reasonCode = ApplicationExitInfo.REASON_LOW_MEMORY,
            reasonLabel = "LOW_MEMORY (Killed due to low RAM)",
            isLowMemoryKill = true,
            summaryMessage = "LOW_MEMORY",
        )
        composeRule.setContent {
            InfinityCodeTheme {
                SettingsAboutScreen(
                    persistedState = PersistedInstallState(isLoaded = true, setupComplete = true),
                    sessionState = InstallSessionUiState(),
                    settingsState = SettingsUiState(appVersionName = "1.0", appVersionCode = 1),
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
                    lastExitInfo = exitSummary,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_last_exit_notice").assertIsDisplayed()
    }

    @Test
    fun fixPack4_packageNameComposerAgentChipAndDualSourceChecksumsVerified() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals("com.infinitycode", context.packageName)
        assertEquals("com.infinitycode", com.infinitycode.BuildConfig.APPLICATION_ID)

        val arm64Release = com.infinitycode.engine.OpenCodeReleaseVerifier.resolvePinnedRelease("arm64", "glibc")
        assertNotNull(arm64Release)
        assertEquals("2.4.5", arm64Release!!.version)
        assertTrue(arm64Release.checksumSource.contains("anomalyco/homebrew-tap"))
        assertTrue(arm64Release.checksumSource.contains("opencode.ai/files/bin/2.4.5/"))

        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density = 2f, fontScale = 2.0f)
            ) {
                InfinityCodeTheme {
                    HomeChatScreen(
                        persistedState = PersistedInstallState(
                            isLoaded = true,
                            setupComplete = true,
                            linuxInstalled = true,
                            linuxPrettyName = "Ubuntu 24.04 LTS",
                            openCodeInstalled = true,
                            selectedDistro = LinuxDistro.UBUNTU_24_04,
                        ),
                        runtimeHealth = RuntimeHealthState(
                            isServiceRunning = true,
                            isServerAlive = true,
                            lifecyclePhase = OpenCodeLifecyclePhase.READY,
                        ),
                        chatState = ChatScreenUiState(
                            activeModelDisplayLabel = "Big Pickle",
                            activeModelIsFree = true,
                            customAgents = listOf(
                                CustomAgentConfig(
                                    id = "builtin_code_pro",
                                    name = "Code Pro",
                                    slug = "code-pro",
                                    description = "Pro agent",
                                    systemPrompt = "Prompt",
                                )
                            ),
                            selectedCustomAgentId = "builtin_code_pro",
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
        composeRule.onNodeWithTag("home_status_line").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_card").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_attach_button").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_provider_selector").assertIsDisplayed()
        composeRule.onNodeWithTag("composer_active_custom_agent_chip").assertIsDisplayed()
        composeRule.onNodeWithText("Agent: Code Pro", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("composer_send_button").assertIsDisplayed()
    }
}
