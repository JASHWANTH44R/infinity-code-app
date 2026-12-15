package com.infinitycode.automation

import android.content.Context
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.AutomationLogDao
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.McpPermissionPolicy
import com.infinitycode.data.db.McpServerEntity
import com.infinitycode.data.db.McpTransport
import com.infinitycode.engine.McpEngine
import com.infinitycode.engine.McpToolInfo
import com.infinitycode.security.LogRedactor
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AutomationScopeSnapshot(
    val isForegroundServiceActive: Boolean = false,
    val activeChatLocalId: String? = null,
    val isActiveChatAutomationEnabled: Boolean = false,
    val mcpServerEnabled: Boolean = false,
    val mcpServerConsented: Boolean = false,
    val mcpDefaultPolicy: McpPermissionPolicy = McpPermissionPolicy.ASK,
    val mcpPerToolPolicies: Map<String, McpPermissionPolicy> = emptyMap(),
    val userSensitivePackages: Set<String> = emptySet(),
    val loopbackPort: Int = AutomationMcpCatalog.DEFAULT_LOOPBACK_PORT,
)

/**
 * Process-wide runtime coordinator linking [LinuxEnvironmentService], [InfinityAutomationAccessibilityService],
 * [AutomationConfirmationGate], [AutomationMcpHttpServer], and active chat scope.
 *
 * Security invariants:
 * - Automation only runs while [LinuxEnvironmentService] is alive (no standalone background daemon).
 * - Per-chat opt-in (`isActiveChatAutomationEnabled`, default false) is strictly enforced on every call.
 * - Disabling the Accessibility Service immediately cancels in-flight tool execution and denies
 *   any pending confirmation dialog.
 */
object AutomationRuntimeBridge {

    val confirmationGate: AutomationConfirmationGate = AutomationConfirmationGate()

    private val _scopeState = MutableStateFlow(AutomationScopeSnapshot())
    val scopeState: StateFlow<AutomationScopeSnapshot> = _scopeState.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var driverRef: AutomationDriver? = null

    private val inFlightJobs = CopyOnWriteArraySet<Job>()

    /** Per-process cryptographically random loopback bearer token (never logged or persisted in plaintext). */
    val loopbackBearerToken: String by lazy {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        bytes.joinToString("") { "%02x".format(it) }.also {
            LogRedactor.registerRuntimeSecret(it)
        }
    }

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    /** Application context for read-only device/app inspection tools; null before initialize. */
    fun appContextOrNull(): Context? = appContext

    fun attachDriver(driver: AutomationDriver?) {
        driverRef = driver
    }

    fun currentDriver(): AutomationDriver? =
        driverRef ?: InfinityAutomationAccessibilityService.currentInstance()

    fun setForegroundServiceActive(active: Boolean, loopbackPort: Int = AutomationMcpCatalog.DEFAULT_LOOPBACK_PORT) {
        _scopeState.value = _scopeState.value.copy(
            isForegroundServiceActive = active,
            loopbackPort = loopbackPort,
        )
        if (!active) {
            cancelInFlightActionsAndRevoke("Infinity Code foreground service stopped.")
        }
    }

    fun setActiveChatScope(chatLocalId: String?, automationEnabled: Boolean) {
        val prev = _scopeState.value
        val chatChanged = prev.activeChatLocalId != chatLocalId
        _scopeState.value = prev.copy(
            activeChatLocalId = chatLocalId,
            isActiveChatAutomationEnabled = automationEnabled,
        )
        if (chatChanged || !automationEnabled) {
            confirmationGate.revokeAllImmediately()
            if (!automationEnabled) {
                cancelInFlightJobs()
            }
        }
    }

    fun setUserSensitivePackages(packages: Set<String>) {
        _scopeState.value = _scopeState.value.copy(userSensitivePackages = packages)
    }

    fun syncBuiltinMcpServerState(server: McpServerEntity?) {
        if (server == null) {
            _scopeState.value = _scopeState.value.copy(
                mcpServerEnabled = false,
                mcpServerConsented = false,
                mcpDefaultPolicy = McpPermissionPolicy.ASK,
                mcpPerToolPolicies = emptyMap(),
            )
            return
        }
        val wasEnabled = _scopeState.value.mcpServerEnabled && _scopeState.value.mcpServerConsented
        val nowEnabled = server.enabled && server.userConsented
        _scopeState.value = _scopeState.value.copy(
            mcpServerEnabled = server.enabled,
            mcpServerConsented = server.userConsented,
            mcpDefaultPolicy = server.defaultPolicy,
            mcpPerToolPolicies = McpEngine.parseToolPermissions(server.toolPermissionsJson),
        )
        if (wasEnabled && !nowEnabled) {
            cancelInFlightActionsAndRevoke("infinity_automation_mcp was disabled or consent revoked.")
        }
    }

    fun registerInFlightJob(job: Job) {
        inFlightJobs.add(job)
    }

    fun unregisterInFlightJob(job: Job) {
        inFlightJobs.remove(job)
    }

    fun onAccessibilityServiceRevoked(reason: String = "Accessibility Service turned off.") {
        driverRef?.hideIndicatorImmediately()
        driverRef = null
        cancelInFlightActionsAndRevoke(reason)
    }

    private fun cancelInFlightJobs() {
        val snapshot = inFlightJobs.toList()
        inFlightJobs.clear()
        snapshot.forEach { it.cancel() }
    }

    private fun cancelInFlightActionsAndRevoke(@Suppress("UNUSED_PARAMETER") reason: String) {
        confirmationGate.revokeAllImmediately()
        cancelInFlightJobs()
        driverRef?.hideIndicatorImmediately()
    }

    fun createBuiltinMcpServerEntity(nowMs: Long = System.currentTimeMillis()): McpServerEntity {
        val toolInfos = AutomationMcpCatalog.tools.map { McpToolInfo(name = it.name, description = it.description) }
        return McpServerEntity(
            id = AutomationMcpCatalog.BUILTIN_SERVER_ID,
            name = AutomationMcpCatalog.BUILTIN_SERVER_NAME,
            transportId = McpTransport.HTTP.id,
            enabled = false, // Disabled by default until user explicitly consents and turns it on
            command = "",
            argsJson = "[]",
            encryptedEnvJson = "",
            envKeysHint = "",
            endpointUrl = AutomationMcpCatalog.DEFAULT_ENDPOINT_URL,
            consentApproved = false, // Explicit user consent required
            serverPermissionId = McpPermissionPolicy.ASK.id,
            toolPermissionsJson = "{}",
            lastStatus = "Built-in · Consent Required",
            lastToolsJson = McpEngine.encodeToolsCache(toolInfos),
            lastLogs = "",
            lastCheckedAtMs = 0L,
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
        )
    }

    suspend fun refreshFromStorage(context: Context) {
        appContext = context.applicationContext
        val db = InfinityDatabase.getInstance(context.applicationContext)
        val prefs = InstallPreferencesRepository(context.applicationContext).getSnapshot()
        setUserSensitivePackages(prefs.automationSensitivePackages)
        val srv = db.mcpServerDao().getById(AutomationMcpCatalog.BUILTIN_SERVER_ID)
        if (srv != null) {
            syncBuiltinMcpServerState(srv)
        }
    }

    fun logDaoOrNull(): AutomationLogDao? =
        appContext?.let { InfinityDatabase.getInstance(it).automationLogDao() }

    fun isAccessibilityEnabledInSystemSettings(): Boolean {
        val ctx = appContext ?: return currentDriver()?.isConnected == true
        return InfinityAutomationAccessibilityService.isServiceEnabledInSettings(ctx)
    }
}
