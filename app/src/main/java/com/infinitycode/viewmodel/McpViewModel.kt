package com.infinitycode.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.automation.AutomationMcpCatalog
import com.infinitycode.automation.AutomationRuntimeBridge
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.McpPermissionPolicy
import com.infinitycode.data.db.McpServerEntity
import com.infinitycode.data.db.McpTransport
import com.infinitycode.engine.McpEngine
import com.infinitycode.engine.McpTestResult
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.ProotRunner
import com.infinitycode.mcp.McpConfigSync
import com.infinitycode.mcp.OpenCodeConfigPaths
import com.infinitycode.mcp.OpenCodeMcpRepository
import com.infinitycode.security.KeystoreSecretStore
import com.infinitycode.security.SecretStore
import com.infinitycode.service.EnvironmentCoordinator
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class McpServerInput(
    val id: String? = null,
    val name: String,
    val transport: McpTransport,
    val command: String = "",
    val args: List<String> = emptyList(),
    val endpointUrl: String = "",
    val envVars: Map<String, String> = emptyMap(),
    val defaultPolicy: McpPermissionPolicy = McpPermissionPolicy.ASK,
    val enabled: Boolean = true,
    val userConsented: Boolean = false,
)

data class McpUiState(
    val servers: List<McpServerEntity> = emptyList(),
    val testingServerId: String? = null,
    val lastTestResultByServer: Map<String, McpTestResult> = emptyMap(),
    val logsByServer: Map<String, List<String>> = emptyMap(),
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
)

class McpViewModel(application: Application) : AndroidViewModel(application) {

    private val db = InfinityDatabase.getInstance(application)
    private val dao = db.mcpServerDao()
    private val prefsRepo = InstallPreferencesRepository(application)
    private val prootRunner = ProotRunner(application)
    private val openCodeClient = OpenCodeClient()
    private val secretStore: SecretStore = KeystoreSecretStore()
    private val mcpEngine = McpEngine()

    private val _uiState = MutableStateFlow(McpUiState())
    val uiState: StateFlow<McpUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (dao.getById(AutomationMcpCatalog.BUILTIN_SERVER_ID) == null) {
                    dao.upsert(AutomationRuntimeBridge.createBuiltinMcpServerEntity())
                }
            }
            dao.observeAll().collect { list ->
                val builtin = list.firstOrNull { it.id == AutomationMcpCatalog.BUILTIN_SERVER_ID }
                AutomationRuntimeBridge.syncBuiltinMcpServerState(builtin)
                // Pin built-in automation server first for visibility
                val ordered = list.sortedWith(
                    compareByDescending<McpServerEntity> { it.id == AutomationMcpCatalog.BUILTIN_SERVER_ID }
                        .thenBy { it.name.lowercase() }
                )
                _uiState.update { it.copy(servers = ordered) }
            }
        }
    }

    fun saveServer(input: McpServerInput) {
        viewModelScope.launch {
            val cleanName = input.name.trim()
            if (cleanName.isEmpty()) {
                _uiState.update { it.copy(errorMessage = "Server name is required.") }
                return@launch
            }
            if (input.transport == McpTransport.STDIO && input.command.trim().isEmpty()) {
                _uiState.update { it.copy(errorMessage = "Executable command is required for stdio MCP.") }
                return@launch
            }
            if (input.transport == McpTransport.HTTP) {
                val u = input.endpointUrl.trim()
                if (!u.startsWith("https://") && !u.startsWith("http://")) {
                    _uiState.update { it.copy(errorMessage = "HTTP endpoint must start with https:// or http://.") }
                    return@launch
                }
            }

            val existing = input.id?.let { dao.getById(it) }
            val now = System.currentTimeMillis()
            val encryptedEnv = if (input.envVars.isNotEmpty()) {
                withContext(Dispatchers.IO) { McpEngine.encryptEnvMap(input.envVars, secretStore) }
            } else {
                existing?.encryptedEnvJson.orEmpty()
            }

            // If command changed on an existing stdio server, revoke prior consent so user re-approves!
            val commandChanged = existing != null &&
                (existing.command != input.command.trim() || existing.argsJson != McpEngine.encodeArgsJson(input.args))
            val consented = when {
                input.transport == McpTransport.HTTP -> true
                commandChanged -> input.userConsented
                else -> input.userConsented || (existing?.userConsented == true)
            }

            val entity = McpServerEntity(
                id = existing?.id ?: ("mcp_" + UUID.randomUUID().toString().take(8)),
                name = cleanName,
                transportId = input.transport.id,
                enabled = input.enabled,
                command = input.command.trim(),
                argsJson = McpEngine.encodeArgsJson(input.args),
                encryptedEnvJson = encryptedEnv,
                envKeysHint = input.envVars.keys.joinToString(", "),
                endpointUrl = input.endpointUrl.trim(),
                consentApproved = consented,
                serverPermissionId = input.defaultPolicy.id,
                toolPermissionsJson = existing?.toolPermissionsJson ?: "{}",
                lastStatus = existing?.lastStatus ?: "Untested",
                lastToolsJson = existing?.lastToolsJson ?: "[]",
                lastLogs = existing?.lastLogs ?: "",
                lastCheckedAtMs = existing?.lastCheckedAtMs ?: 0L,
                createdAtMs = existing?.createdAtMs ?: now,
                updatedAtMs = now,
            )
            dao.upsert(entity)
            val renamed = existing?.takeIf { it.name.trim() != entity.name.trim() }
            val reenabled = entity.takeIf { existing != null && !existing.enabled && entity.enabled }
            syncMcpToOpenCodeConfig(removed = renamed, reenabled = reenabled)
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    bannerMessage = "Saved MCP server '${entity.name}' (secrets encrypted with Android Keystore).",
                )
            }
        }
    }

    fun grantStdioConsent(serverId: String) = grantServerConsent(serverId)

    fun grantServerConsent(serverId: String) {
        viewModelScope.launch {
            val srv = dao.getById(serverId) ?: return@launch
            val updated = srv.copy(
                consentApproved = true,
                enabled = if (McpEngine.isBuiltinAutomationServer(srv)) true else srv.enabled,
                lastStatus = if (McpEngine.isBuiltinAutomationServer(srv)) "Built-in · Consented" else srv.lastStatus,
                updatedAtMs = System.currentTimeMillis(),
            )
            dao.upsert(updated)
            if (McpEngine.isBuiltinAutomationServer(updated)) {
                AutomationRuntimeBridge.syncBuiltinMcpServerState(updated)
            }
            syncMcpToOpenCodeConfig(reenabled = updated.takeIf { !srv.enabled && updated.enabled })
            _uiState.update { it.copy(bannerMessage = "Granted execution consent for '${srv.name}'.") }
        }
    }

    fun toggleEnabled(serverId: String, enabled: Boolean) {
        viewModelScope.launch {
            val srv = dao.getById(serverId) ?: return@launch
            val updated = srv.copy(enabled = enabled, updatedAtMs = System.currentTimeMillis())
            dao.upsert(updated)
            if (McpEngine.isBuiltinAutomationServer(updated)) {
                AutomationRuntimeBridge.syncBuiltinMcpServerState(updated)
            }
            syncMcpToOpenCodeConfig(reenabled = updated.takeIf { enabled })
        }
    }

    fun setServerDefaultPermission(serverId: String, policy: McpPermissionPolicy) {
        viewModelScope.launch {
            val srv = dao.getById(serverId) ?: return@launch
            val updated = srv.copy(serverPermissionId = policy.id, updatedAtMs = System.currentTimeMillis())
            dao.upsert(updated)
            if (McpEngine.isBuiltinAutomationServer(updated)) {
                AutomationRuntimeBridge.syncBuiltinMcpServerState(updated)
            }
        }
    }

    fun setToolPermission(serverId: String, toolName: String, policy: McpPermissionPolicy) {
        viewModelScope.launch {
            val srv = dao.getById(serverId) ?: return@launch
            val map = McpEngine.parseToolPermissions(srv.toolPermissionsJson).toMutableMap()
            map[toolName] = policy
            val updated = srv.copy(
                toolPermissionsJson = McpEngine.encodeToolPermissions(map),
                updatedAtMs = System.currentTimeMillis(),
            )
            dao.upsert(updated)
            if (McpEngine.isBuiltinAutomationServer(updated)) {
                AutomationRuntimeBridge.syncBuiltinMcpServerState(updated)
            }
        }
    }

    fun deleteServer(serverId: String) {
        if (serverId == AutomationMcpCatalog.BUILTIN_SERVER_ID) {
            _uiState.update {
                it.copy(errorMessage = "Built-in 'infinity_automation_mcp' cannot be removed. Disable it with the switch instead.")
            }
            return
        }
        viewModelScope.launch {
            val srv = dao.getById(serverId) ?: return@launch
            dao.deleteById(serverId)
            syncMcpToOpenCodeConfig(removed = srv)
            _uiState.update { it.copy(bannerMessage = "Removed MCP server.") }
        }
    }

    fun testServerConnection(serverId: String) {
        viewModelScope.launch {
            val srv = dao.getById(serverId) ?: return@launch
            _uiState.update { it.copy(testingServerId = serverId, errorMessage = null) }
            val (decryptedEnv, selectedDistro) = withContext(Dispatchers.IO) {
                val env = McpEngine.decryptEnvMap(srv.encryptedEnvJson, secretStore)
                val distro = runCatching { prefsRepo.getSnapshot().selectedDistro }
                    .getOrDefault(com.infinitycode.model.LinuxDistro.UBUNTU_24_04)
                env to distro
            }
            val result = mcpEngine.testConnection(
                server = srv,
                decryptedEnv = decryptedEnv,
                timeoutMs = 8_000L,
                stdioProcessFactory = if (srv.mcpTransport == McpTransport.STDIO) {
                    { cmd, env ->
                        prootRunner.buildProcessBuilder(selectedDistro, cmd, env).start()
                    }
                } else null,
            )
            dao.upsert(
                srv.copy(
                    lastToolsJson = if (result.success) McpEngine.encodeToolsCache(result.tools) else srv.lastToolsJson,
                    lastStatus = result.status,
                    lastLogs = result.error.orEmpty(),
                    lastCheckedAtMs = System.currentTimeMillis(),
                    updatedAtMs = System.currentTimeMillis(),
                )
            )
            EnvironmentCoordinator.appendLog(
                "MCP",
                "Test '${srv.name}': ${result.status}${result.error?.let { " ($it)" } ?: ""}",
                isError = !result.success,
            )
            _uiState.update { state ->
                state.copy(
                    testingServerId = null,
                    lastTestResultByServer = state.lastTestResultByServer + (serverId to result),
                    logsByServer = state.logsByServer + (serverId to result.logs),
                )
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(bannerMessage = null, errorMessage = null) }
    }

    private suspend fun syncMcpToOpenCodeConfig(
        removed: McpServerEntity? = null,
        reenabled: McpServerEntity? = null,
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = prefsRepo.getSnapshot()
            val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
            if (rootfs.exists()) {
                val allServers = dao.getAll()
                val allProviders = db.providerDao().getAll()
                openCodeClient.writeOpenCodeConfig(
                    rootfsDir = rootfs,
                    providers = allProviders,
                ).getOrThrow()
                val repository = OpenCodeMcpRepository(OpenCodeConfigPaths.defaultConfig(rootfs))
                removed?.let { McpConfigSync.removeServer(repository, it).getOrThrow() }
                McpConfigSync.sync(
                    repository = repository,
                    servers = allServers,
                    builtinUrl = "http://127.0.0.1:${AutomationRuntimeBridge.scopeState.value.loopbackPort}${AutomationMcpCatalog.ENDPOINT_PATH}",
                    builtinBearerToken = AutomationRuntimeBridge.loopbackBearerToken,
                ).getOrThrow()
                reenabled?.let { McpConfigSync.setEnabled(repository, it, true).getOrThrow() }
            }
        }
    }
}
