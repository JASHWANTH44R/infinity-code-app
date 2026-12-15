package com.infinitycode

import android.content.Context
import android.text.InputType
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.analysis.AnalysisToolCatalog
import com.infinitycode.automation.AutomationConfirmationDialogContent
import com.infinitycode.automation.AutomationConfirmationGate
import com.infinitycode.automation.AutomationDriver
import com.infinitycode.automation.AutomationMcpCatalog
import com.infinitycode.automation.AutomationMcpHttpServer
import com.infinitycode.automation.AutomationPolicyEngine
import com.infinitycode.automation.AutomationRiskReason
import com.infinitycode.automation.AutomationRuntimeBridge
import com.infinitycode.automation.AutomationScopeSnapshot
import com.infinitycode.automation.AutomationToolExecutor
import com.infinitycode.automation.ConfirmationRequest
import com.infinitycode.automation.DriverActionResult
import com.infinitycode.automation.RectCoords
import com.infinitycode.automation.ScreenshotCaptureResult
import com.infinitycode.automation.UiTreeNode
import com.infinitycode.automation.UiTreeSnapshot
import com.infinitycode.data.db.AutomationLogEntity
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.McpPermissionPolicy
import com.infinitycode.ui.screens.AutomationSettingsScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.AutomationSettingsUiState
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
class AutomationMcpTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: InfinityDatabase

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, InfinityDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        AutomationRuntimeBridge.onAccessibilityServiceRevoked("test teardown")
        db.close()
    }

    // -------------------------------------------------------------------------
    // 1. Code-Enforced Policy Engine Tests
    // -------------------------------------------------------------------------

    @Test
    fun policyEngine_requiresConfirmationOnFirstActionAndAfterTenMinIdle() {
        val firstEval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_GET_UI_TREE,
            foregroundPackage = "com.example.notes",
            hasApprovedSession = false,
            lastActionAtMs = 0L,
            nowMs = 1_000_000L,
        )
        assertTrue(firstEval.requiresConfirmation)
        assertTrue(AutomationRiskReason.NEW_SESSION in firstEval.reasons)
        assertTrue(firstEval.isSessionPromptOnly)

        // Within 10 minutes of last action -> low-risk tool does not re-prompt
        val activeEval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_SCROLL,
            foregroundPackage = "com.example.notes",
            hasApprovedSession = true,
            lastActionAtMs = 1_000_000L,
            nowMs = 1_000_000L + 5L * 60L * 1000L,
        )
        assertFalse(activeEval.requiresConfirmation)

        // At/past 10 minutes idle -> must re-prompt even for low-risk scroll
        val idleEval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_SCROLL,
            foregroundPackage = "com.example.notes",
            hasApprovedSession = true,
            lastActionAtMs = 1_000_000L,
            nowMs = 1_000_000L + AutomationPolicyEngine.SESSION_IDLE_RECONFIRM_MS,
        )
        assertTrue(idleEval.requiresConfirmation)
        assertTrue(AutomationRiskReason.IDLE_TIMEOUT in idleEval.reasons)
        assertTrue(idleEval.isSessionPromptOnly)
    }

    @Test
    fun policyEngine_detectsPasswordInputTypeAndOtpNearbyLabels() {
        val passwordNode = UiTreeNode(
            id = "e1",
            className = "android.widget.EditText",
            bounds = RectCoords(10, 100, 400, 180),
            editable = true,
            isPassword = true,
        )
        assertTrue(AutomationPolicyEngine.isSensitivePasswordOrOtpNode(passwordNode))

        val inputTypeNode = UiTreeNode(
            id = "e2",
            className = "android.widget.EditText",
            bounds = RectCoords(10, 200, 400, 280),
            editable = true,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        assertTrue(AutomationPolicyEngine.isSensitivePasswordOrOtpNode(inputTypeNode))

        val otpLabel = UiTreeNode(
            id = "e3",
            text = "Enter your 6-digit OTP verification code",
            bounds = RectCoords(10, 300, 400, 350),
        )
        val plainOtpField = UiTreeNode(
            id = "e4",
            className = "android.widget.EditText",
            bounds = RectCoords(10, 370, 400, 450),
            editable = true,
        )
        val snap = UiTreeSnapshot(
            generationId = 1L,
            capturedAtMs = 100L,
            foregroundPackage = "com.example.auth",
            nodes = listOf(otpLabel, plainOtpField),
        )
        val eval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_TYPE_TEXT,
            foregroundPackage = "com.example.auth",
            targetNode = plainOtpField,
            currentTree = snap,
            hasApprovedSession = true,
            lastActionAtMs = 1_000L,
            nowMs = 2_000L,
        )
        assertTrue(eval.requiresConfirmation)
        assertTrue(AutomationRiskReason.PASSWORD_OR_OTP in eval.reasons)
        assertTrue(eval.isSensitiveText)
    }

    @Test
    fun policyEngine_blocksSystemPermissionsInstallerDestructiveAndSensitivePackages() {
        val permEval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_TAP,
            foregroundPackage = "com.google.android.permissioncontroller",
            targetNode = UiTreeNode(id = "e1", text = "While using the app", clickable = true),
            hasApprovedSession = true,
            lastActionAtMs = 1_000L,
            nowMs = 2_000L,
        )
        assertTrue(permEval.requiresConfirmation)
        assertTrue(AutomationRiskReason.PERMISSION_OR_SYSTEM_DIALOG in permEval.reasons)

        val payEval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_TAP,
            foregroundPackage = "com.example.shop",
            targetNode = UiTreeNode(id = "e2", text = "Pay now $99", clickable = true),
            hasApprovedSession = true,
            lastActionAtMs = 1_000L,
            nowMs = 2_000L,
        )
        assertTrue(payEval.requiresConfirmation)
        assertTrue(AutomationRiskReason.DESTRUCTIVE_OR_FINANCIAL_ACTION in payEval.reasons)

        val uninstallSettingsEval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_TAP,
            foregroundPackage = "com.android.settings",
            targetNode = UiTreeNode(id = "e3", text = "Clear data", clickable = true),
            hasApprovedSession = true,
            lastActionAtMs = 1_000L,
            nowMs = 2_000L,
        )
        assertTrue(uninstallSettingsEval.requiresConfirmation)
        assertTrue(AutomationRiskReason.DESTRUCTIVE_OR_FINANCIAL_ACTION in uninstallSettingsEval.reasons)

        // User-editable sensitive list starts empty (no false match when empty)
        val emptySensitiveEval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_TAP,
            foregroundPackage = "com.example.mybank",
            targetNode = UiTreeNode(id = "e4", text = "Balance", clickable = true),
            userSensitivePackages = emptySet(),
            hasApprovedSession = true,
            lastActionAtMs = 1_000L,
            nowMs = 2_000L,
        )
        assertFalse(emptySensitiveEval.requiresConfirmation)

        // Once user adds package to sensitive list -> ALWAYS requires confirmation
        val listedSensitiveEval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_TAP,
            foregroundPackage = "com.example.mybank",
            targetNode = UiTreeNode(id = "e4", text = "Balance", clickable = true),
            userSensitivePackages = setOf("com.example.mybank"),
            hasApprovedSession = true,
            lastActionAtMs = 1_000L,
            nowMs = 2_000L,
        )
        assertTrue(listedSensitiveEval.requiresConfirmation)
        assertTrue(AutomationRiskReason.SENSITIVE_PACKAGE in listedSensitiveEval.reasons)
        assertTrue(listedSensitiveEval.isSensitiveText)
    }

    @Test
    fun policyEngine_conservativeFallbackOnUnknownPackageOrRawCoords() {
        val unknownPkgEval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_TAP,
            foregroundPackage = null,
            targetNode = UiTreeNode(id = "e1", text = "OK", clickable = true),
            hasApprovedSession = true,
            lastActionAtMs = 1_000L,
            nowMs = 2_000L,
        )
        assertTrue(unknownPkgEval.requiresConfirmation)
        assertTrue(AutomationRiskReason.UNKNOWN_FOREGROUND_PACKAGE in unknownPkgEval.reasons)

        val rawCoordsEval = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = AutomationMcpCatalog.TOOL_TAP,
            foregroundPackage = "com.example.app",
            targetNode = null,
            usedRawCoordinatesWithoutNode = true,
            hasApprovedSession = true,
            lastActionAtMs = 1_000L,
            nowMs = 2_000L,
        )
        assertTrue(rawCoordsEval.requiresConfirmation)
        assertTrue(AutomationRiskReason.UNKNOWN_TARGET_FALLBACK in rawCoordsEval.reasons)
    }

    @Test
    fun policyEngine_packageNormalizationAndTypedTextRedaction() {
        assertEquals("com.example.bank", AutomationPolicyEngine.normalizePackageInput("  Com.Example.Bank "))
        assertNull(AutomationPolicyEngine.normalizePackageInput("invalid"))
        assertNull(AutomationPolicyEngine.normalizePackageInput("com.bad package"))
        assertEquals("[REDACTED · 6 chars]", AutomationPolicyEngine.redactTypedTextForLog("s3cr3t"))
    }

    // -------------------------------------------------------------------------
    // 2. Executor Gates, Element Staleness, Confirmation, Overlay & Revocation
    // -------------------------------------------------------------------------

    @Test
    fun executor_blocksWhenAnyPrerequisiteGateIsClosed() = runBlocking {
        val driver = FakeAutomationDriver()
        val gate = AutomationConfirmationGate()
        var scope = AutomationScopeSnapshot(
            isForegroundServiceActive = false,
            activeChatLocalId = "chat_1",
            isActiveChatAutomationEnabled = true,
            mcpServerEnabled = true,
            mcpServerConsented = true,
        )
        val executor = AutomationToolExecutor(
            driverProvider = { driver },
            scopeProvider = { scope },
            confirmationGate = gate,
            logDaoProvider = { db.automationLogDao() },
            isServiceEnabledProvider = { driver.isConnected },
        )

        // Gate 1: Foreground service stopped
        val r1 = executor.executeTool(AutomationMcpCatalog.TOOL_GET_UI_TREE, JSONObject())
        assertTrue(r1.isError)
        assertTrue(r1.contentText.contains("foreground service", ignoreCase = true))

        // Gate 2: MCP server unconsented
        scope = scope.copy(isForegroundServiceActive = true, mcpServerConsented = false)
        val r2 = executor.executeTool(AutomationMcpCatalog.TOOL_GET_UI_TREE, JSONObject())
        assertTrue(r2.isError)
        assertTrue(r2.contentText.contains("consent", ignoreCase = true))

        // Gate 3: Per-chat toggle OFF (even if MCP & service are ON)
        scope = scope.copy(mcpServerConsented = true, isActiveChatAutomationEnabled = false)
        val r3 = executor.executeTool(AutomationMcpCatalog.TOOL_GET_UI_TREE, JSONObject())
        assertTrue(r3.isError)
        assertTrue(r3.contentText.contains("Phone control is OFF for this chat", ignoreCase = true))

        // Gate 4: Accessibility Service disconnected
        scope = scope.copy(isActiveChatAutomationEnabled = true)
        driver.isConnected = false
        val r4 = executor.executeTool(AutomationMcpCatalog.TOOL_GET_UI_TREE, JSONObject())
        assertTrue(r4.isError)
        assertTrue(r4.contentText.contains("Accessibility Service is not enabled", ignoreCase = true))

        // Gate 5: Tool explicitly set to DENY
        driver.isConnected = true
        scope = scope.copy(mcpPerToolPolicies = mapOf(AutomationMcpCatalog.TOOL_GET_UI_TREE to McpPermissionPolicy.DENY))
        val r5 = executor.executeTool(AutomationMcpCatalog.TOOL_GET_UI_TREE, JSONObject())
        assertTrue(r5.isError)
        assertTrue(r5.contentText.contains("DENY", ignoreCase = true))
    }

    @Test
    fun executor_enforcesFreshElementIdsRedactsPasswordsAndLogsWithIndicator() = runBlocking {
        val driver = FakeAutomationDriver()
        val gate = AutomationConfirmationGate()
        val scope = AutomationScopeSnapshot(
            isForegroundServiceActive = true,
            activeChatLocalId = "chat_1",
            isActiveChatAutomationEnabled = true,
            mcpServerEnabled = true,
            mcpServerConsented = true,
        )
        val seenRequests = mutableListOf<ConfirmationRequest>()
        var autoApproveNext = true

        val executor = AutomationToolExecutor(
            driverProvider = { driver },
            scopeProvider = { scope },
            confirmationGate = gate,
            logDaoProvider = { db.automationLogDao() },
            isServiceEnabledProvider = { driver.isConnected },
            customConfirmationLauncher = { req ->
                seenRequests += req
                gate.resolveDecision(req.requestId, approved = autoApproveNext)
            },
        )

        // First call (new session) prompts for confirmation, then returns fresh UI tree with redacted password
        val treeResult = executor.executeTool(AutomationMcpCatalog.TOOL_GET_UI_TREE, JSONObject())
        assertFalse(treeResult.isError)
        assertEquals(1, seenRequests.size)
        assertTrue(AutomationRiskReason.NEW_SESSION in seenRequests[0].reasons)
        assertTrue(treeResult.contentText.contains("[REDACTED]"))
        assertFalse(treeResult.contentText.contains("superSecret123"))
        assertEquals(1, driver.indicatorStarts)
        assertEquals(1, driver.indicatorEnds)

        // Tap valid element e1 (non-sensitive "Search") -> no extra prompt within session
        val tapOk = executor.executeTool(AutomationMcpCatalog.TOOL_TAP, JSONObject().put("element_id", "e1"))
        assertFalse(tapOk.isError)
        assertEquals(1, seenRequests.size)
        assertEquals(1, driver.tapsPerformed.size)

        // Capture a NEW tree generation where e1 no longer exists (only e10 exists)
        driver.nextTreeNodes = listOf(
            UiTreeNode(id = "e10", text = "Pay now", bounds = RectCoords(20, 20, 200, 100), clickable = true),
            UiTreeNode(id = "e11", text = "", hintText = "Password", bounds = RectCoords(20, 120, 300, 200), editable = true, isPassword = true),
        )
        val tree2 = executor.executeTool(AutomationMcpCatalog.TOOL_GET_UI_TREE, JSONObject())
        assertFalse(tree2.isError)

        // Stale ID "e1" from generation 1 MUST be rejected
        val staleTap = executor.executeTool(AutomationMcpCatalog.TOOL_TAP, JSONObject().put("element_id", "e1"))
        assertTrue(staleTap.isError)
        assertTrue(staleTap.contentText.contains("Stale or unknown element_id", ignoreCase = true))

        // Typing into password field e11 MUST prompt even within active session; denying blocks it & logs redacted text
        autoApproveNext = false
        val deniedType = executor.executeTool(
            AutomationMcpCatalog.TOOL_TYPE_TEXT,
            JSONObject().put("element_id", "e11").put("text", "MyBankPass99"),
        )
        assertTrue(deniedType.isError)
        assertTrue(deniedType.contentText.contains("DENIED", ignoreCase = true))
        assertEquals(2, seenRequests.size)
        assertTrue(AutomationRiskReason.PASSWORD_OR_OTP in seenRequests[1].reasons)
        assertTrue(seenRequests[1].isSensitiveText)
        assertFalse(seenRequests[1].textPreview.orEmpty().contains("MyBankPass99"))
        assertTrue(driver.typedTexts.isEmpty())

        // Verify Room audit log recorded redacted summary while preserving raw text only in typedTextRaw column
        val logs = db.automationLogDao().observeRecent(20).first()
        val typeLog = logs.first { it.toolName == AutomationMcpCatalog.TOOL_TYPE_TEXT }
        assertEquals("DENIED", typeLog.outcome)
        assertFalse(typeLog.summary.contains("MyBankPass99"))
        assertTrue(typeLog.summary.contains("[REDACTED"))
        assertEquals("MyBankPass99", typeLog.typedTextRaw)
    }

    @Test
    fun executor_screenshotHandlesApiSupportAndInstantRevocationDeniesPendingDialog() = runBlocking {
        val driver = FakeAutomationDriver()
        driver.supportsScreenshot = false
        val gate = AutomationRuntimeBridge.confirmationGate
        gate.revokeAllImmediately()

        val scope = AutomationScopeSnapshot(
            isForegroundServiceActive = true,
            activeChatLocalId = "chat_rev",
            isActiveChatAutomationEnabled = true,
            mcpServerEnabled = true,
            mcpServerConsented = true,
        )
        AutomationRuntimeBridge.attachDriver(driver)

        val executor = AutomationToolExecutor(
            driverProvider = { AutomationRuntimeBridge.currentDriver() },
            scopeProvider = { scope },
            confirmationGate = gate,
            logDaoProvider = { db.automationLogDao() },
            isServiceEnabledProvider = { AutomationRuntimeBridge.currentDriver()?.isConnected == true },
            customConfirmationLauncher = { /* intentionally leave pending until revoked */ },
        )

        // Start a call that suspends on confirmation dialog, then revoke Accessibility Service immediately
        val pending = async {
            executor.executeTool(AutomationMcpCatalog.TOOL_GET_UI_TREE, JSONObject())
        }
        delay(80L)
        assertNotNull(gate.activeRequest.value)

        AutomationRuntimeBridge.onAccessibilityServiceRevoked("User toggled Accessibility OFF")
        val revokedResult = pending.await()
        assertTrue(revokedResult.isError)
        assertNull(gate.activeRequest.value)
        assertTrue(driver.indicatorHiddenImmediately)

        // Re-attach driver and test unsupported screenshot returns clean error (not crash)
        AutomationRuntimeBridge.attachDriver(driver)
        val executor2 = AutomationToolExecutor(
            driverProvider = { driver },
            scopeProvider = { scope },
            confirmationGate = AutomationConfirmationGate(),
            logDaoProvider = { db.automationLogDao() },
            isServiceEnabledProvider = { true },
            customConfirmationLauncher = { req ->
                // Auto-approve session prompt
                req.let { /* resolved below */ }
            },
        )
        val gate2 = AutomationConfirmationGate()
        val executor3 = AutomationToolExecutor(
            driverProvider = { driver },
            scopeProvider = { scope },
            confirmationGate = gate2,
            logDaoProvider = { db.automationLogDao() },
            isServiceEnabledProvider = { true },
            customConfirmationLauncher = { req -> gate2.resolveDecision(req.requestId, true) },
        )
        val ssRes = executor3.executeTool(AutomationMcpCatalog.TOOL_SCREENSHOT, JSONObject())
        assertTrue(ssRes.isError)
        assertTrue(ssRes.contentText.contains("Android 11", ignoreCase = true))
        assertNotNull(executor2)
    }

    // -------------------------------------------------------------------------
    // 3. Loopback HTTP MCP Server + Built-in Registration Tests
    // -------------------------------------------------------------------------

    @Test
    fun loopbackMcpServer_enforcesBearerAuthAndExposesExactTenTools() = runBlocking {
        val driver = FakeAutomationDriver()
        val executor = AutomationToolExecutor(
            driverProvider = { driver },
            scopeProvider = {
                AutomationScopeSnapshot(
                    isForegroundServiceActive = true,
                    activeChatLocalId = "chat_http",
                    isActiveChatAutomationEnabled = true,
                    mcpServerEnabled = true,
                    mcpServerConsented = true,
                )
            },
            confirmationGate = AutomationConfirmationGate(),
            logDaoProvider = { db.automationLogDao() },
            isServiceEnabledProvider = { true },
        )

        val token = "test_loopback_secret_token_12345"
        val server = AutomationMcpHttpServer(
            executor = executor,
            authTokenProvider = { token },
            preferredPort = 0, // ephemeral port on 127.0.0.1
        )
        val port = server.start()
        try {
            assertTrue(port > 0)
            val endpoint = URL("http://127.0.0.1:$port/mcp")

            // 1. Missing Bearer token -> 401 Unauthorized
            val unauthConn = (endpoint.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            unauthConn.outputStream.use { it.write("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray()) }
            assertEquals(401, unauthConn.responseCode)

            // 2. Valid Bearer token -> tools/list returns the 13 automation tools plus the 3
            // read-only static analysis tools (no shell/adb/install beyond the gated adb tool)
            val listResp = postJsonRpc(
                endpoint = endpoint,
                bearerToken = token,
                body = """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""",
            )
            assertEquals(200, listResp.first)
            val toolsArr = JSONObject(listResp.second).getJSONObject("result").getJSONArray("tools")
            assertEquals(16, toolsArr.length())
            val toolNames = (0 until toolsArr.length()).map { toolsArr.getJSONObject(it).getString("name") }.toSet()
            assertTrue(AutomationMcpCatalog.TOOL_GET_UI_TREE in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_SCREENSHOT in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_TAP in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_TYPE_TEXT in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_SCROLL in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_SWIPE in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_LAUNCH_APP in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_PRESS_KEY in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_WAIT_FOR in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_GET_STATUS in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_LIST_APPS in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_GET_DEVICE_INFO in toolNames)
            assertTrue(AutomationMcpCatalog.TOOL_ADB_SHELL in toolNames)
            assertTrue(AnalysisToolCatalog.TOOL_DECOMPILE_JAVA in toolNames)
            assertTrue(AnalysisToolCatalog.TOOL_READ_MANIFEST in toolNames)
            assertTrue(AnalysisToolCatalog.TOOL_INSPECT_NATIVE_LIB in toolNames)
            assertFalse(toolNames.any { it.contains("install") })

            // 3. Valid Bearer token -> tools/call automation_get_status succeeds
            val statusResp = postJsonRpc(
                endpoint = endpoint,
                bearerToken = token,
                body = """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"automation_get_status","arguments":{}}}""",
            )
            assertEquals(200, statusResp.first)
            val statusObj = JSONObject(statusResp.second).getJSONObject("result")
            assertFalse(statusObj.getBoolean("isError"))
            val textPayload = statusObj.getJSONArray("content").getJSONObject(0).getString("text")
            assertTrue(textPayload.contains("\"active_chat_automation_enabled\": true"))
        } finally {
            server.stop()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Compose UI Tests (Confirmation Dialog & Automation Settings Screen)
    // -------------------------------------------------------------------------

    @Test
    fun confirmationDialog_displaysMetadataReasonsAndDefaultDeny() {
        var denied = false
        var allowed = false
        val request = ConfirmationRequest(
            requestId = "req_1",
            toolName = AutomationMcpCatalog.TOOL_TYPE_TEXT,
            targetPackage = "com.example.bank",
            reasons = listOf(AutomationRiskReason.PASSWORD_OR_OTP, AutomationRiskReason.SENSITIVE_PACKAGE),
            actionSummary = "Type [REDACTED · 6 chars] into [PASSWORD FIELD]",
            textPreview = "Type [REDACTED · 6 chars] into [PASSWORD FIELD]",
            isSensitiveText = true,
            screenshotCropBase64 = null,
            isSessionPromptOnly = false,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                AutomationConfirmationDialogContent(
                    request = request,
                    onDeny = { denied = true },
                    onAllow = { allowed = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("automation_confirm_title").assertIsDisplayed()
        composeRule.onNodeWithTag("automation_confirm_tool_name").assertTextContains("automation_type_text", substring = true)
        composeRule.onNodeWithTag("automation_confirm_target_pkg").assertTextContains("com.example.bank", substring = true)
        composeRule.onNodeWithText(AutomationRiskReason.PASSWORD_OR_OTP.title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(AutomationRiskReason.SENSITIVE_PACKAGE.title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("automation_confirm_deny_button").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(denied)
        assertFalse(allowed)
    }

    @Test
    fun automationSettingsScreen_showsPlainExplanationEmptySensitiveListAndRedactedLogToggle() {
        val addedPackages = mutableListOf<String>()
        val sampleLog = AutomationLogEntity(
            id = "log_1",
            timestampMs = 1_700_000_000_000L,
            chatLocalId = "chat_1",
            toolName = AutomationMcpCatalog.TOOL_TYPE_TEXT,
            targetPackage = "com.example.notes",
            outcome = "ALLOWED",
            summary = "Typed [REDACTED · 11 chars] into Note field (ok).",
            typedTextRaw = "hello world",
        )

        composeRule.setContent {
            InfinityCodeTheme {
                AutomationSettingsScreen(
                    uiState = AutomationSettingsUiState(
                        isServiceEnabledInSettings = false,
                        isServiceConnected = false,
                        sensitivePackages = emptyList(),
                        logs = listOf(sampleLog),
                    ),
                    onRefreshStatus = {},
                    onAddSensitivePackage = { addedPackages += it },
                    onRemoveSensitivePackage = {},
                    onClearLogs = {},
                    onDismissMessages = {},
                    onOpenMcpManager = {},
                    onBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Status Off + plain explanation visible
        composeRule.onNodeWithTag("automation_service_status_text")
            .assertIsDisplayed()
            .assertTextContains("Accessibility Service: Off", substring = true)
        composeRule.onNodeWithText("What enabling this grants (plain explanation):").assertIsDisplayed()
        composeRule.onNodeWithTag("automation_open_settings_button").assertIsDisplayed()

        // Sensitive apps list starts empty & accepts user input
        composeRule.onNodeWithTag("automation_settings_screen")
            .performScrollToNode(hasTestTag("automation_sensitive_empty_text"))
        composeRule.onNodeWithTag("automation_sensitive_empty_text").assertIsDisplayed()
        composeRule.onNodeWithTag("automation_add_sensitive_pkg_input").performTextInput("com.example.wallet")
        composeRule.onNodeWithTag("automation_add_sensitive_pkg_button").performClick()
        assertEquals(listOf("com.example.wallet"), addedPackages)

        // Log typed text is redacted by default until user clicks Show
        composeRule.onNodeWithTag("automation_settings_screen")
            .performScrollToNode(hasTestTag("automation_log_item_log_1"))
        composeRule.onNodeWithTag("automation_log_typed_log_1")
            .assertIsDisplayed()
            .assertTextContains("[REDACTED · 11 chars]", substring = true)

        composeRule.onNodeWithTag("automation_log_reveal_log_1").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("automation_log_typed_log_1")
            .assertTextContains("hello world", substring = true)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun postJsonRpc(endpoint: URL, bearerToken: String, body: String): Pair<Int, String> {
        val conn = (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3_000
            readTimeout = 5_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $bearerToken")
        }
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.use { BufferedReader(InputStreamReader(it)).readText() }.orEmpty()
        return code to text
    }

    private class FakeAutomationDriver : AutomationDriver {
        override var isConnected: Boolean = true
        override var supportsScreenshot: Boolean = true
        var fgPackage: String? = "com.example.notes"
        private var gen = 0L

        var nextTreeNodes: List<UiTreeNode> = listOf(
            UiTreeNode(id = "e1", text = "Search", bounds = RectCoords(10, 10, 200, 90), clickable = true),
            UiTreeNode(id = "e2", text = "superSecret123", bounds = RectCoords(10, 110, 300, 190), editable = true, isPassword = true),
        )

        val tapsPerformed = mutableListOf<Pair<Int, Int>>()
        val typedTexts = mutableListOf<String>()
        var indicatorStarts = 0
        var indicatorEnds = 0
        var indicatorHiddenImmediately = false

        override fun getForegroundPackage(): String? = fgPackage

        override fun captureUiTree(): UiTreeSnapshot {
            gen += 1
            return UiTreeSnapshot(
                generationId = gen,
                capturedAtMs = System.currentTimeMillis(),
                foregroundPackage = fgPackage,
                nodes = nextTreeNodes,
            )
        }

        override suspend fun captureScreenshot(
            format: String,
            maxWidth: Int,
            quality: Int,
            cropBounds: RectCoords?,
        ): ScreenshotCaptureResult {
            return if (!supportsScreenshot) {
                ScreenshotCaptureResult(
                    success = false,
                    error = "Screenshots require Android 11 (API 30) or higher.",
                )
            } else {
                ScreenshotCaptureResult(
                    success = true,
                    base64 = "ZmFrZV9qcGVn",
                    mimeType = "image/jpeg",
                    width = maxWidth,
                    height = 800,
                )
            }
        }

        override suspend fun performTap(x: Int, y: Int, nodeId: String?): DriverActionResult {
            tapsPerformed += x to y
            return DriverActionResult(true, "Tapped ($x, $y)")
        }

        override suspend fun performTypeText(text: String, nodeId: String?, x: Int?, y: Int?): DriverActionResult {
            typedTexts += text
            return DriverActionResult(true, "Typed ${text.length} chars")
        }

        override suspend fun performScroll(direction: String, nodeId: String?, x: Int?, y: Int?): DriverActionResult =
            DriverActionResult(true, "Scrolled $direction")

        override suspend fun performSwipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long): DriverActionResult =
            DriverActionResult(true, "Swiped")

        override fun launchApp(packageName: String): DriverActionResult =
            DriverActionResult(true, "Launched $packageName")

        override fun performPressKey(key: String): DriverActionResult =
            DriverActionResult(true, "Pressed $key")

        override fun onActionIndicatorStart(label: String) {
            indicatorStarts += 1
        }

        override fun onActionIndicatorEnd() {
            indicatorEnds += 1
        }

        override fun hideIndicatorImmediately() {
            indicatorHiddenImmediately = true
        }

        override fun launchConfirmationUi(request: ConfirmationRequest) {
            // No-op in fake driver
        }
    }
}
