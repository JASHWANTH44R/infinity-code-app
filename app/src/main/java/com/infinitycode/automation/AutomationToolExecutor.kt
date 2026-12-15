package com.infinitycode.automation

import com.infinitycode.data.db.AutomationLogDao
import com.infinitycode.data.db.AutomationLogEntity
import com.infinitycode.data.db.McpPermissionPolicy
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class AutomationToolCallResult(
    val isError: Boolean,
    val contentText: String,
    val structuredJson: JSONObject? = null,
)

/**
 * Executes all 10 `infinity_automation_mcp` tools with strict, code-enforced safety checks:
 * 1. Foreground service (`LinuxEnvironmentService`) must be active.
 * 2. Accessibility Service must be enabled and connected.
 * 3. Built-in MCP server must be enabled & user-consented (and tool not set to DENY).
 * 4. Active chat must explicitly have "Allow this chat to control my phone" turned ON.
 * 5. Element IDs (`e1`, `e2`, ...) are validated strictly against the latest [UiTreeSnapshot].
 * 6. [AutomationPolicyEngine] determines mandatory confirmation dialogs in code (default Deny).
 * 7. [AutomationOverlayIndicator] is shown during active actions and cleared within <1s.
 * 8. Every action (allowed, denied, blocked, error) is persisted to Room with typed text redacted by default.
 */
class AutomationToolExecutor(
    private val driverProvider: () -> AutomationDriver? = { AutomationRuntimeBridge.currentDriver() },
    private val scopeProvider: () -> AutomationScopeSnapshot = { AutomationRuntimeBridge.scopeState.value },
    private val confirmationGate: AutomationConfirmationGate = AutomationRuntimeBridge.confirmationGate,
    private val logDaoProvider: () -> AutomationLogDao? = { AutomationRuntimeBridge.logDaoOrNull() },
    private val isServiceEnabledProvider: () -> Boolean = {
        AutomationRuntimeBridge.currentDriver()?.isConnected == true ||
            AutomationRuntimeBridge.isAccessibilityEnabledInSystemSettings()
    },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val customConfirmationLauncher: ((ConfirmationRequest) -> Unit)? = null,
) {
    @Volatile
    private var latestSnapshot: UiTreeSnapshot? = null

    fun clearLatestTreeSnapshot() {
        latestSnapshot = null
    }

    suspend fun executeTool(toolName: String, arguments: JSONObject): AutomationToolCallResult {
        val parentJob = currentCoroutineContext().job
        val executionJob = Job(parentJob)
        AutomationRuntimeBridge.registerInFlightJob(executionJob)
        try {
            return withContext(executionJob) {
                executeToolInternal(toolName, arguments)
            }
        } catch (e: CancellationException) {
            if (!parentJob.isActive) throw e
            withContext(NonCancellable) {
                recordLog(
                    toolName = toolName,
                    targetPackage = driverProvider()?.getForegroundPackage() ?: "unknown",
                    outcome = "BLOCKED",
                    summary = "Action cancelled because Automation access was revoked mid-execution.",
                    typedTextRaw = null,
                )
            }
            return AutomationToolCallResult(
                isError = true,
                contentText = "Automation action cancelled: Accessibility Service or chat permission was revoked.",
            )
        } finally {
            AutomationRuntimeBridge.unregisterInFlightJob(executionJob)
            executionJob.complete()
        }
    }

    private suspend fun executeToolInternal(toolName: String, arguments: JSONObject): AutomationToolCallResult {
        val scope = scopeProvider()
        val driver = driverProvider()
        val fgPkg = driver?.getForegroundPackage()

        // Static analysis tools are independent of Accessibility/automation gating: they run
        // read-only tools on a workspace file under the foreground service. They enforce their
        // own acknowledgement + install + WorkspacePathGuard checks.
        if (toolName in com.infinitycode.analysis.AnalysisToolNames.ALL) {
            val manager = com.infinitycode.analysis.AnalysisRuntimeBridge.manager
                ?: return AutomationToolCallResult(
                    isError = true,
                    contentText = "Android Analysis Tools are not available: the Infinity Code foreground service is not running.",
                )
            return manager.execute(toolName, arguments)
        }

        // `automation_get_status` is read-only metadata, still strictly gated behind service/MCP status reporting.
        if (toolName == AutomationMcpCatalog.TOOL_GET_STATUS) {
            val statusJson = JSONObject().apply {
                put("foreground_service_active", scope.isForegroundServiceActive)
                put("accessibility_service_enabled", isServiceEnabledProvider())
                put("accessibility_service_connected", driver?.isConnected == true)
                put("mcp_server_enabled", scope.mcpServerEnabled)
                put("mcp_server_consented", scope.mcpServerConsented)
                put("active_chat_id", scope.activeChatLocalId ?: JSONObject.NULL)
                put("active_chat_automation_enabled", scope.isActiveChatAutomationEnabled)
                put("foreground_package", fgPkg ?: JSONObject.NULL)
                put("screenshot_supported", driver?.supportsScreenshot == true)
                put("sensitive_packages_count", scope.userSensitivePackages.size)
            }
            recordLog(
                toolName = toolName,
                targetPackage = fgPkg ?: "none",
                outcome = "ALLOWED",
                summary = "Checked automation status (connected=${driver?.isConnected == true}, chatAllowed=${scope.isActiveChatAutomationEnabled}).",
                typedTextRaw = null,
            )
            return AutomationToolCallResult(
                isError = false,
                contentText = statusJson.toString(2),
                structuredJson = statusJson,
            )
        }

        // Read-only device inspection is equally safe and never needs phone control.
        if (toolName == AutomationMcpCatalog.TOOL_LIST_APPS) {
            val context = AutomationRuntimeBridge.appContextOrNull()
                ?: return AutomationToolCallResult(true, "App list unavailable: application context is not initialized.")
            return listInstalledApps(context, arguments)
        }
        if (toolName == AutomationMcpCatalog.TOOL_GET_DEVICE_INFO) {
            val context = AutomationRuntimeBridge.appContextOrNull()
                ?: return AutomationToolCallResult(true, "Device info unavailable: application context is not initialized.")
            return deviceInfo(context)
        }

        // Pre-flight gate 1: App foreground service lifecycle (no standalone background daemon)
        if (!scope.isForegroundServiceActive) {
            return blockedResult(
                toolName = toolName,
                targetPackage = fgPkg ?: "unknown",
                reason = "Automation is unavailable: Infinity Code's foreground service is not running.",
            )
        }

        // Pre-flight gate 2: Built-in MCP server enabled & user-consented
        if (!scope.mcpServerEnabled || !scope.mcpServerConsented) {
            return blockedResult(
                toolName = toolName,
                targetPackage = fgPkg ?: "unknown",
                reason = "Automation MCP server 'infinity_automation_mcp' is disabled or awaiting user consent in MCP Servers.",
            )
        }

        val toolPolicy = scope.mcpPerToolPolicies[toolName] ?: scope.mcpDefaultPolicy
        if (toolPolicy == McpPermissionPolicy.DENY) {
            return blockedResult(
                toolName = toolName,
                targetPackage = fgPkg ?: "unknown",
                reason = "Tool '$toolName' is set to DENY in MCP Server permissions.",
            )
        }

        // Pre-flight gate 3: Per-chat explicit toggle (default OFF, never global)
        val activeChatId = scope.activeChatLocalId
        if (activeChatId.isNullOrBlank() || !scope.isActiveChatAutomationEnabled) {
            return blockedResult(
                toolName = toolName,
                targetPackage = fgPkg ?: "unknown",
                reason = "Phone control is OFF for this chat. Turn on 'Allow this chat to control my phone' in chat options first.",
            )
        }

        // Pre-flight gate 4: Accessibility Service explicitly enabled & bound
        if (driver == null || !driver.isConnected || !isServiceEnabledProvider()) {
            latestSnapshot = null
            return blockedResult(
                toolName = toolName,
                targetPackage = fgPkg ?: "unknown",
                reason = "Accessibility Service is not enabled. Enable 'Infinity Code Automation' in Settings > Automation.",
            )
        }

        // Resolve target node & validate element_id freshness BEFORE policy evaluation
        val requestedElementId = arguments.optString("element_id", "").trim().takeIf { it.isNotEmpty() }
        val rawX = if (arguments.has("x") && !arguments.isNull("x")) arguments.optInt("x") else null
        val rawY = if (arguments.has("y") && !arguments.isNull("y")) arguments.optInt("y") else null
        val explicitTargetPkg = arguments.optString("package_name", "").trim().takeIf { it.isNotEmpty() }
        val typedText = if (toolName == AutomationMcpCatalog.TOOL_TYPE_TEXT) arguments.optString("text", "") else null

        var resolvedNode: UiTreeNode? = null
        var usedRawCoordsWithoutNode = false

        if (requestedElementId != null) {
            val snap = latestSnapshot
            if (snap == null) {
                return errorResult(
                    toolName = toolName,
                    targetPackage = fgPkg ?: "unknown",
                    message = "No active UI tree snapshot. Call automation_get_ui_tree first before referencing '$requestedElementId'.",
                )
            }
            val match = snap.nodeById[requestedElementId]
            if (match == null) {
                return errorResult(
                    toolName = toolName,
                    targetPackage = fgPkg ?: "unknown",
                    message = "Stale or unknown element_id '$requestedElementId' (not in latest UI tree generation ${snap.generationId}). Call automation_get_ui_tree again.",
                )
            }
            resolvedNode = match
        } else if (rawX != null && rawY != null) {
            val snap = latestSnapshot
            resolvedNode = snap?.findDeepestNodeAt(rawX, rawY)
            if (resolvedNode == null) {
                usedRawCoordsWithoutNode = true
            }
        } else if (toolName == AutomationMcpCatalog.TOOL_TYPE_TEXT) {
            // Focused input without element_id or coordinates -> check if latest tree has a focused editable node
            resolvedNode = latestSnapshot?.nodes?.firstOrNull { it.focused && it.editable }
            if (resolvedNode == null) {
                usedRawCoordsWithoutNode = true
            }
        }

        // Evaluate code-enforced confirmation policy (NEVER prompt-dependent)
        val sessionKey = "${activeChatId}:${scope.loopbackPort}"
        val evaluation = AutomationPolicyEngine.evaluateConfirmationRequirement(
            toolName = toolName,
            foregroundPackage = fgPkg,
            explicitTargetPackage = explicitTargetPkg,
            targetNode = resolvedNode,
            currentTree = latestSnapshot,
            userSensitivePackages = scope.userSensitivePackages,
            hasApprovedSession = confirmationGate.hasApprovedSession(sessionKey),
            lastActionAtMs = confirmationGate.getLastActionAtMs(),
            nowMs = clockMs(),
            usedRawCoordinatesWithoutNode = usedRawCoordsWithoutNode,
        )

        if (evaluation.requiresConfirmation) {
            val cropBounds = resolvedNode?.bounds ?: if (rawX != null && rawY != null) {
                RectCoords(rawX - 60, rawY - 60, rawX + 60, rawY + 60)
            } else {
                null
            }
            val cropBase64 = if (
                !evaluation.isSessionPromptOnly &&
                (toolName == AutomationMcpCatalog.TOOL_TAP || toolName == AutomationMcpCatalog.TOOL_TYPE_TEXT) &&
                driver.supportsScreenshot &&
                cropBounds != null
            ) {
                driver.captureScreenshot(format = "jpeg", maxWidth = 480, quality = 70, cropBounds = cropBounds).base64
            } else {
                null
            }

            val textPreview = when {
                toolName == AutomationMcpCatalog.TOOL_TYPE_TEXT -> {
                    val raw = typedText.orEmpty()
                    if (evaluation.isSensitiveText) {
                        "Type ${AutomationPolicyEngine.redactTypedTextForLog(raw)} into ${resolvedNode?.displayLabel() ?: "focused field"}"
                    } else {
                        "Type \"${raw.take(80)}\" into ${resolvedNode?.displayLabel() ?: "focused field"}"
                    }
                }
                toolName == AutomationMcpCatalog.TOOL_TAP -> {
                    val targetDesc = resolvedNode?.displayLabel()
                        ?: if (rawX != null && rawY != null) "coordinates ($rawX, $rawY)" else "screen target"
                    "Tap $targetDesc"
                }
                toolName == AutomationMcpCatalog.TOOL_LAUNCH_APP -> "Launch app ${explicitTargetPkg.orEmpty()}"
                toolName == AutomationMcpCatalog.TOOL_ADB_SHELL ->
                    "Shell: ${arguments.optString("command", "").take(140)}"
                else -> "Run $toolName"
            }

            val request = ConfirmationRequest(
                requestId = "confirm_" + UUID.randomUUID().toString(),
                toolName = toolName,
                targetPackage = explicitTargetPkg ?: fgPkg ?: "unknown (unavailable)",
                reasons = evaluation.reasons,
                actionSummary = if (evaluation.isSessionPromptOnly) {
                    "Agent wants to control your screen in this chat."
                } else {
                    textPreview
                },
                textPreview = textPreview,
                isSensitiveText = evaluation.isSensitiveText,
                screenshotCropBase64 = cropBase64,
                isSessionPromptOnly = evaluation.isSessionPromptOnly,
                createdAtMs = clockMs(),
            )

            val approved = confirmationGate.awaitUserDecision(
                request = request,
                sessionKey = sessionKey,
                onLaunchUi = { req ->
                    customConfirmationLauncher?.invoke(req) ?: driver.launchConfirmationUi(req)
                },
            )
            if (!approved) {
                val reasonSummary = evaluation.reasons.joinToString(", ") { it.title }
                recordLog(
                    toolName = toolName,
                    targetPackage = explicitTargetPkg ?: fgPkg ?: "unknown",
                    outcome = "DENIED",
                    summary = "User denied confirmation ($reasonSummary)${typedText?.let { " · ${AutomationPolicyEngine.redactTypedTextForLog(it)}" } ?: ""}.",
                    typedTextRaw = typedText,
                )
                return AutomationToolCallResult(
                    isError = true,
                    contentText = "Action '$toolName' was DENIED by the user (code-enforced confirmation gate: $reasonSummary).",
                )
            }

            // Re-verify service & chat scope immediately after dialog returns (in case user disabled service mid-dialog)
            val refreshedScope = scopeProvider()
            val refreshedDriver = driverProvider()
            if (
                !refreshedScope.isForegroundServiceActive ||
                !refreshedScope.isActiveChatAutomationEnabled ||
                refreshedScope.activeChatLocalId != activeChatId ||
                refreshedDriver == null ||
                !refreshedDriver.isConnected ||
                !isServiceEnabledProvider()
            ) {
                return blockedResult(
                    toolName = toolName,
                    targetPackage = fgPkg ?: "unknown",
                    reason = "Automation permission or Accessibility Service was revoked before execution.",
                )
            }
        }

        // Execute with visible persistent overlay indicator (automatically clears <= 750ms after completion)
        driver.onActionIndicatorStart(toolName.removePrefix("automation_"))
        try {
            val result = dispatchToolToDriver(
                toolName = toolName,
                arguments = arguments,
                driver = driver,
                resolvedNode = resolvedNode,
                rawX = rawX,
                rawY = rawY,
                typedText = typedText,
                explicitTargetPkg = explicitTargetPkg,
            )
            confirmationGate.recordActionCompleted(sessionKey, clockMs())
            val targetPkgForLog = explicitTargetPkg ?: driver.getForegroundPackage() ?: fgPkg ?: "unknown"
            val logSummary = when (toolName) {
                AutomationMcpCatalog.TOOL_TYPE_TEXT ->
                    "Typed ${AutomationPolicyEngine.redactTypedTextForLog(typedText.orEmpty())} into ${resolvedNode?.displayLabel() ?: "field"} (${if (result.isError) "error" else "ok"})."
                else -> result.contentText.replace('\n', ' ').take(180)
            }
            recordLog(
                toolName = toolName,
                targetPackage = targetPkgForLog,
                outcome = if (result.isError) "ERROR" else "ALLOWED",
                summary = logSummary,
                typedTextRaw = typedText,
            )
            return result
        } finally {
            driver.onActionIndicatorEnd()
        }
    }

    /** Read-only: installed launchable apps, filtered by an optional substring. */
    private fun listInstalledApps(context: Context, arguments: JSONObject): AutomationToolCallResult {
        val filter = arguments.optString("filter", "").trim()
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcherIntent, 0)
            .mapNotNull { it.activityInfo?.applicationInfo }
            .distinctBy { it.packageName }
            .map { info -> pm.getApplicationLabel(info).toString() to info.packageName }
            .filter { filter.isBlank() || it.first.contains(filter, true) || it.second.contains(filter, true) }
            .sortedBy { it.first.lowercase(Locale.US) }
        val array = JSONArray()
        apps.forEach { array.put(JSONObject().put("label", it.first).put("package", it.second)) }
        val json = JSONObject().put("count", apps.size).put("apps", array)
        return AutomationToolCallResult(isError = false, contentText = json.toString(2), structuredJson = json)
    }

    /** Read-only: a small device and network summary for the agent. */
    private fun deviceInfo(context: Context): AutomationToolCallResult {
        val metrics = context.resources.displayMetrics
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val battery = (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = connectivity?.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
        val networkType = when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "other"
        }
        val json = JSONObject()
            .put("android_version", Build.VERSION.RELEASE)
            .put("api_level", Build.VERSION.SDK_INT)
            .put("manufacturer", Build.MANUFACTURER)
            .put("model", Build.MODEL)
            .put("screen_px", "${metrics.widthPixels}x${metrics.heightPixels}")
            .put("density_dpi", metrics.densityDpi)
            .put("locale", Locale.getDefault().toLanguageTag())
            .put("time_zone", java.util.TimeZone.getDefault().id)
            .put("screen_on", power?.isInteractive ?: true)
            .put("battery_percent", battery)
            .put("network_type", networkType)
        return AutomationToolCallResult(isError = false, contentText = json.toString(2), structuredJson = json)
    }

    private suspend fun dispatchToolToDriver(
        toolName: String,
        arguments: JSONObject,
        driver: AutomationDriver,
        resolvedNode: UiTreeNode?,
        rawX: Int?,
        rawY: Int?,
        typedText: String?,
        explicitTargetPkg: String?,
    ): AutomationToolCallResult {
        return when (toolName) {
            AutomationMcpCatalog.TOOL_GET_UI_TREE -> {
                val snap = driver.captureUiTree()
                latestSnapshot = snap
                val json = snap.toJson()
                AutomationToolCallResult(isError = false, contentText = json.toString(), structuredJson = json)
            }

            AutomationMcpCatalog.TOOL_SCREENSHOT -> {
                val format = arguments.optString("format", "jpeg")
                val maxWidth = arguments.optInt("max_width", 1080).coerceIn(320, 1280)
                val quality = arguments.optInt("quality", 75).coerceIn(30, 85)
                val cap = driver.captureScreenshot(format = format, maxWidth = maxWidth, quality = quality)
                if (!cap.success || cap.base64 == null) {
                    AutomationToolCallResult(isError = true, contentText = cap.error ?: "Screenshot capture failed.")
                } else {
                    val json = JSONObject().apply {
                        put("mime_type", cap.mimeType)
                        put("width", cap.width)
                        put("height", cap.height)
                        put("base64", cap.base64)
                    }
                    AutomationToolCallResult(isError = false, contentText = json.toString(), structuredJson = json)
                }
            }

            AutomationMcpCatalog.TOOL_TAP -> {
                val tapX = resolvedNode?.bounds?.centerX ?: rawX
                val tapY = resolvedNode?.bounds?.centerY ?: rawY
                if (tapX == null || tapY == null) {
                    return AutomationToolCallResult(
                        isError = true,
                        contentText = "automation_tap requires either a valid element_id or numeric (x, y) coordinates.",
                    )
                }
                val res = driver.performTap(tapX, tapY, resolvedNode?.id)
                AutomationToolCallResult(isError = !res.success, contentText = res.message)
            }

            AutomationMcpCatalog.TOOL_TYPE_TEXT -> {
                val text = typedText ?: ""
                val tx = resolvedNode?.bounds?.centerX ?: rawX
                val ty = resolvedNode?.bounds?.centerY ?: rawY
                val res = driver.performTypeText(text = text, nodeId = resolvedNode?.id, x = tx, y = ty)
                AutomationToolCallResult(isError = !res.success, contentText = res.message)
            }

            AutomationMcpCatalog.TOOL_SCROLL -> {
                val direction = arguments.optString("direction", "").trim()
                if (direction.isEmpty()) {
                    return AutomationToolCallResult(isError = true, contentText = "direction (up, down, left, right) is required.")
                }
                val sx = resolvedNode?.bounds?.centerX ?: rawX
                val sy = resolvedNode?.bounds?.centerY ?: rawY
                val res = driver.performScroll(direction = direction, nodeId = resolvedNode?.id, x = sx, y = sy)
                AutomationToolCallResult(isError = !res.success, contentText = res.message)
            }

            AutomationMcpCatalog.TOOL_SWIPE -> {
                if (!arguments.has("start_x") || !arguments.has("start_y") ||
                    !arguments.has("end_x") || !arguments.has("end_y")
                ) {
                    return AutomationToolCallResult(
                        isError = true,
                        contentText = "automation_swipe requires start_x, start_y, end_x, and end_y.",
                    )
                }
                val res = driver.performSwipe(
                    startX = arguments.optInt("start_x"),
                    startY = arguments.optInt("start_y"),
                    endX = arguments.optInt("end_x"),
                    endY = arguments.optInt("end_y"),
                    durationMs = arguments.optLong("duration_ms", 300L).coerceIn(100L, 2_000L),
                )
                AutomationToolCallResult(isError = !res.success, contentText = res.message)
            }

            AutomationMcpCatalog.TOOL_LAUNCH_APP -> {
                val pkg = explicitTargetPkg.orEmpty()
                if (pkg.isBlank()) {
                    return AutomationToolCallResult(isError = true, contentText = "package_name is required.")
                }
                val res = driver.launchApp(pkg)
                AutomationToolCallResult(isError = !res.success, contentText = res.message)
            }

            AutomationMcpCatalog.TOOL_PRESS_KEY -> {
                val key = arguments.optString("key", "").trim()
                if (key.isEmpty()) {
                    return AutomationToolCallResult(isError = true, contentText = "key is required (back, home, recents, notifications, quick_settings).")
                }
                val res = driver.performPressKey(key)
                AutomationToolCallResult(isError = !res.success, contentText = res.message)
            }

            AutomationMcpCatalog.TOOL_ADB_SHELL -> {
                val context = AutomationRuntimeBridge.appContextOrNull()
                    ?: return AutomationToolCallResult(
                        isError = true,
                        contentText = "Shell access is unavailable: application context is not initialized.",
                    )
                val prefs = com.infinitycode.data.InstallPreferencesRepository(context).getSnapshot()
                if (!prefs.automationShellAccessEnabled) {
                    return AutomationToolCallResult(
                        isError = true,
                        contentText = "Shell access is disabled. Turn it on in Settings > ADB Connect.",
                    )
                }
                val command = arguments.optString("command", "").trim()
                if (command.isEmpty()) {
                    return AutomationToolCallResult(isError = true, contentText = "command is required.")
                }
                val timeout = arguments.optInt("timeout_seconds", 30).coerceIn(1, 300)
                DeviceShellAccess.run(context, command, timeout).fold(
                    onSuccess = { result ->
                        val json = JSONObject().put("exit_code", result.exitCode).put("output", result.output)
                        AutomationToolCallResult(
                            isError = result.exitCode != 0,
                            contentText = json.toString(2),
                            structuredJson = json,
                        )
                    },
                    onFailure = { error ->
                        AutomationToolCallResult(
                            isError = true,
                            contentText = "Shell command failed: ${error.message ?: error.javaClass.simpleName}",
                        )
                    },
                )
            }

            AutomationMcpCatalog.TOOL_WAIT_FOR -> {
                val wantText = arguments.optString("text", "").trim()
                val wantViewId = arguments.optString("view_id", "").trim()
                val wantPkg = arguments.optString("package_name", "").trim()
                if (wantText.isEmpty() && wantViewId.isEmpty() && wantPkg.isEmpty()) {
                    return AutomationToolCallResult(
                        isError = true,
                        contentText = "automation_wait_for requires at least one of text, view_id, or package_name.",
                    )
                }
                val timeoutMs = arguments.optLong("timeout_ms", 5_000L).coerceIn(500L, 15_000L)
                val deadline = clockMs() + timeoutMs
                while (clockMs() <= deadline) {
                    if (!driver.isConnected || !isServiceEnabledProvider()) {
                        return AutomationToolCallResult(isError = true, contentText = "Accessibility Service disconnected while waiting.")
                    }
                    val snap = driver.captureUiTree()
                    latestSnapshot = snap
                    val pkgMatched = wantPkg.isEmpty() || snap.foregroundPackage.equals(wantPkg, ignoreCase = true)
                    val nodeMatched = if (wantText.isEmpty() && wantViewId.isEmpty()) {
                        true
                    } else {
                        snap.nodes.any { node ->
                            val tMatch = wantText.isEmpty() ||
                                node.text.contains(wantText, ignoreCase = true) ||
                                node.contentDescription.contains(wantText, ignoreCase = true)
                            val idMatch = wantViewId.isEmpty() ||
                                node.viewIdResourceName.contains(wantViewId, ignoreCase = true)
                            tMatch && idMatch
                        }
                    }
                    if (pkgMatched && nodeMatched) {
                        val json = JSONObject().apply {
                            put("matched", true)
                            put("generation_id", snap.generationId)
                            put("foreground_package", snap.foregroundPackage ?: JSONObject.NULL)
                        }
                        return AutomationToolCallResult(isError = false, contentText = json.toString(), structuredJson = json)
                    }
                    delay(250L)
                }
                AutomationToolCallResult(
                    isError = true,
                    contentText = "Timed out after ${timeoutMs}ms waiting for condition.",
                )
            }

            else -> AutomationToolCallResult(
                isError = true,
                contentText = "Unknown automation tool '$toolName'.",
            )
        }
    }

    private suspend fun blockedResult(
        toolName: String,
        targetPackage: String,
        reason: String,
    ): AutomationToolCallResult {
        recordLog(
            toolName = toolName,
            targetPackage = targetPackage,
            outcome = "BLOCKED",
            summary = reason,
            typedTextRaw = null,
        )
        return AutomationToolCallResult(isError = true, contentText = reason)
    }

    private suspend fun errorResult(
        toolName: String,
        targetPackage: String,
        message: String,
    ): AutomationToolCallResult {
        recordLog(
            toolName = toolName,
            targetPackage = targetPackage,
            outcome = "ERROR",
            summary = message,
            typedTextRaw = null,
        )
        return AutomationToolCallResult(isError = true, contentText = message)
    }

    private suspend fun recordLog(
        toolName: String,
        targetPackage: String,
        outcome: String,
        summary: String,
        typedTextRaw: String?,
    ) {
        val dao = logDaoProvider() ?: return
        runCatching {
            dao.insert(
                AutomationLogEntity(
                    id = "alog_" + UUID.randomUUID().toString(),
                    timestampMs = clockMs(),
                    chatLocalId = scopeProvider().activeChatLocalId,
                    toolName = toolName,
                    targetPackage = targetPackage.ifBlank { "unknown" },
                    outcome = outcome,
                    summary = summary.take(300),
                    typedTextRaw = typedTextRaw,
                )
            )
        }
    }
}
