package com.infinitycode.viewmodel

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.ProviderRepository
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeInspectionSnapshot
import com.infinitycode.engine.OpenCodeManagerEngine
import com.infinitycode.engine.OpenCodeReleaseVerifier
import com.infinitycode.engine.ProotRunner
import com.infinitycode.engine.ReverseEngineerAgentManager
import com.infinitycode.model.BundledOpenCodeAgents
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.LinuxEnvironmentService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class OpenCodeManagerUiState(
    val inspection: OpenCodeInspectionSnapshot? = null,
    val isInspecting: Boolean = false,
    val isProbingCatalog: Boolean = false,
    val bannerMessage: String? = null,
    val checkingUpdate: Boolean = false,
    val latestVersion: String? = null,
    val updateMessage: String? = null,
    val providerApiChecking: Boolean = false,
    val providerApiResults: List<com.infinitycode.engine.OpenCodeProviderApiProbe> = emptyList(),
)

class OpenCodeManagerViewModel(application: Application) : AndroidViewModel(application) {

    private val db = InfinityDatabase.getInstance(application)
    private val providerRepo = ProviderRepository(db.providerDao())
    private val prefsRepo = InstallPreferencesRepository(application)
    private val prootRunner = ProotRunner(application)
    private val openCodeClient = OpenCodeClient()
    private val reverseEngineerAgentManager = ReverseEngineerAgentManager(application)

    val persistedState: StateFlow<PersistedInstallState> = prefsRepo.stateFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = PersistedInstallState(isLoaded = false),
    )

    val sessionState: StateFlow<InstallSessionUiState> = EnvironmentCoordinator.sessionState

    private val _uiState = MutableStateFlow(OpenCodeManagerUiState())
    val uiState: StateFlow<OpenCodeManagerUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            prefsRepo.ensureBundledAgentsSeeded()
        }
        refreshInspection()
    }

    fun refreshInspection() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isInspecting = true)
            val prefs = prefsRepo.getSnapshot()
            val distro = prefs.selectedDistro
            val snapshot = withContext(Dispatchers.IO) {
                val rootfs = prootRunner.rootfsDir(distro)
                var guestVersion = prefs.openCodeVersion
                var guestArch = prefs.linuxArch
                var whichPath = ""
                if (rootfs.exists() && prootRunner.prootBinary.exists() && prootRunner.prootBinary.canExecute()) {
                    runCatching {
                        val probe = prootRunner.runCommand(
                            distro = distro,
                            guestCommand = listOf(
                                "/bin/sh",
                                "-c",
                                "echo ARCH:\$(uname -m); echo WHICH:\$(command -v opencode 2>/dev/null || true); echo VER:\$(/root/.opencode/bin/opencode --version 2>/dev/null | head -n 1 || true)",
                            ),
                            timeoutSeconds = 15L,
                        )
                        probe.output.lineSequence().forEach { line ->
                            when {
                                line.startsWith("ARCH:") -> guestArch = line.removePrefix("ARCH:").trim().ifBlank { guestArch }
                                line.startsWith("WHICH:") -> whichPath = line.removePrefix("WHICH:").trim()
                                line.startsWith("VER:") -> guestVersion = line.removePrefix("VER:").trim().ifBlank { guestVersion }
                            }
                        }
                    }
                }
                OpenCodeManagerEngine.inspectOpenCodeFilesystem(
                    filesDir = getApplication<Application>().filesDir,
                    distro = distro,
                    guestVersion = guestVersion,
                    guestArch = guestArch,
                    guestWhichPath = whichPath,
                    basicAuthConfigured = prefs.serverPassword.isNotBlank(),
                )
            }
            _uiState.value = _uiState.value.copy(
                inspection = snapshot,
                isInspecting = false,
            )
        }
    }

    fun startServer() {
        val distro = persistedState.value.selectedDistro
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_START_SERVER, distro)
        _uiState.value = _uiState.value.copy(bannerMessage = "Starting OpenCode on 127.0.0.1:4096…")
    }

    fun stopServer() {
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_STOP_SERVER)
        _uiState.value = _uiState.value.copy(bannerMessage = "Stopped OpenCode foreground service.")
    }

    fun restartServer() {
        val distro = persistedState.value.selectedDistro
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_RESTART_SERVER, distro)
        _uiState.value = _uiState.value.copy(bannerMessage = "Restarting OpenCode…")
    }

    fun checkHealthNow() {
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_HEALTH_CHECK)
    }

    fun updateOpenCode() {
        val distro = persistedState.value.selectedDistro
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_UPDATE_OPENCODE, distro)
        _uiState.value = _uiState.value.copy(
            bannerMessage = "Downloading & SHA-256 verifying pinned OpenCode v${OpenCodeReleaseVerifier.PINNED_VERSION}…",
        )
    }

    fun installUnverifiedOpenCodeScriptConfirmed() {
        val distro = persistedState.value.selectedDistro
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_UPDATE_OPENCODE,
            distro,
            allowUnverifiedInstall = true,
        )
        _uiState.value = _uiState.value.copy(
            bannerMessage = "Running user-confirmed unverified OpenCode install script (curl | bash)…",
        )
    }

    fun probeRawCatalogNow() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isProbingCatalog = true)
            val password = prefsRepo.ensureServerPassword()
            val port = sessionState.value.runtimeHealth.port
            val res = openCodeClient.fetchModelCatalog(port = port, password = password)
            _uiState.value = _uiState.value.copy(
                isProbingCatalog = false,
                bannerMessage = if (res.success) {
                    "Catalog probe succeeded on ${res.endpoint}: ${res.models.size} model(s) parsed."
                } else {
                    res.error ?: "Catalog probe returned 0 models."
                },
            )
        }
    }

    fun repairOpenCode() {
        val distro = persistedState.value.selectedDistro
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_REPAIR_OPENCODE, distro)
        _uiState.value = _uiState.value.copy(bannerMessage = "Repairing OpenCode executable, PATH, and config permissions…")
    }

    fun reinstallOpenCodePreservingLinux() {
        val distro: LinuxDistro = persistedState.value.selectedDistro
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                OpenCodeManagerEngine.wipeOpenCodeBinaryOnly(getApplication<Application>().filesDir, distro)
            }
            LinuxEnvironmentService.sendAction(
                getApplication(),
                LinuxEnvironmentService.ACTION_INSTALL_OPENCODE,
                distro,
                forceClean = true,
            )
            _uiState.value = _uiState.value.copy(
                bannerMessage = "Reinstalling pinned SHA-256 verified OpenCode v${OpenCodeReleaseVerifier.PINNED_VERSION} (Linux rootfs and /root/workspace preserved).",
            )
        }
    }

    fun saveCustomAgent(agent: CustomAgentConfig, selectImmediately: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = prefsRepo.saveCustomAgent(agent)
            val saved = updated.firstOrNull { it.id == agent.id }
                ?: updated.firstOrNull { it.name.equals(agent.name.trim(), ignoreCase = true) }
            if (selectImmediately && saved != null) {
                prefsRepo.setSelectedCustomAgentId(saved.id)
            }
            val prefs = prefsRepo.getSnapshot()
            val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
            if (rootfs.exists()) {
                openCodeClient.writeOpenCodeConfig(
                    rootfsDir = rootfs,
                    providers = providerRepo.getAll(),
                    customAgents = updated,
                )
                val health = sessionState.value.runtimeHealth
                if (health.isServerAlive) {
                    val password = prefsRepo.ensureServerPassword()
                    openCodeClient.reloadConfig(port = health.port, password = password)
                }
            }
            _uiState.value = _uiState.value.copy(
                bannerMessage = "Saved custom agent \"${saved?.name ?: agent.name}\" (synced to OpenCode agents/${saved?.slug ?: agent.slug}.md).",
            )
            refreshInspection()
        }
    }

    fun deleteCustomAgent(agentId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = prefsRepo.deleteCustomAgent(agentId)
            val prefs = prefsRepo.getSnapshot()
            val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
            if (rootfs.exists()) {
                openCodeClient.writeOpenCodeConfig(
                    rootfsDir = rootfs,
                    providers = providerRepo.getAll(),
                    customAgents = updated,
                )
                val health = sessionState.value.runtimeHealth
                if (health.isServerAlive) {
                    val password = prefsRepo.ensureServerPassword()
                    openCodeClient.reloadConfig(port = health.port, password = password)
                }
            }
            _uiState.value = _uiState.value.copy(bannerMessage = "Deleted custom agent.")
            refreshInspection()
        }
    }

    fun selectCustomAgent(agentId: String?) {
        viewModelScope.launch {
            prefsRepo.setSelectedCustomAgentId(agentId.orEmpty())
            val selectedName = persistedState.value.customAgents.firstOrNull { it.id == agentId }?.name
            _uiState.value = _uiState.value.copy(
                bannerMessage = if (selectedName != null) {
                    "Active custom agent set to \"$selectedName\"."
                } else {
                    "Switched back to built-in OpenCode Agent mode."
                },
            )
        }
    }

    fun importCustomAgentFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val displayName = runCatching {
                app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                    }
            }.getOrNull().orEmpty().ifBlank { "Imported Agent" }

            val rawText = runCatching {
                app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()

            if (rawText.isNullOrBlank()) {
                _uiState.value = _uiState.value.copy(bannerMessage = "Could not read selected Markdown agent file.")
                return@launch
            }
            val parsed = BundledOpenCodeAgents.parseOpenCodeAgentMarkdown(
                rawMarkdown = rawText,
                fallbackName = displayName,
            )
            if (parsed == null) {
                _uiState.value = _uiState.value.copy(bannerMessage = "Selected file did not contain valid agent instructions.")
                return@launch
            }
            saveCustomAgent(parsed, selectImmediately = true)
        }
    }

    fun createReverseEngineerAgent(reset: Boolean = false) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(bannerMessage = "Saving the Reverse Engineer agent…")
            reverseEngineerAgentManager.create(reset)
                .onSuccess { _uiState.value = _uiState.value.copy(bannerMessage = it.message) }
                .onFailure {
                    _uiState.value = _uiState.value.copy(
                        bannerMessage = "Could not save the Reverse Engineer agent: ${it.message ?: "unknown error"}",
                    )
                }
            refreshInspection()
        }
    }

    fun restoreCodeProPreset() {
        viewModelScope.launch(Dispatchers.IO) {
            val preset = BundledOpenCodeAgents.loadCodeProAgent(getApplication())
            if (preset == null) {
                _uiState.value = _uiState.value.copy(bannerMessage = "Bundled Code Pro agent file not found.")
                return@launch
            }
            saveCustomAgent(preset, selectImmediately = true)
        }
    }

    fun checkProviderApi() {
        _uiState.update { it.copy(providerApiChecking = true, providerApiResults = emptyList()) }
        viewModelScope.launch {
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            val password = runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")
            val results = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                openCodeClient.probeProviderApi(port = health.port, password = password)
            }
            _uiState.update { it.copy(providerApiChecking = false, providerApiResults = results) }
        }
    }

    fun checkForUpdates() {
        _uiState.update { it.copy(checkingUpdate = true, updateMessage = null) }
        viewModelScope.launch {
            val installed = persistedState.value.openCodeVersion
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val client = okhttp3.OkHttpClient()
                    val request = okhttp3.Request.Builder()
                        .url("https://api.github.com/repos/anomalyco/opencode/releases/latest")
                        .header("Accept", "application/vnd.github+json")
                        .get()
                        .build()
                    client.newCall(request).execute().use { resp ->
                        if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
                        org.json.JSONObject(resp.body?.string().orEmpty()).optString("tag_name").removePrefix("v")
                    }
                }
            }
            result.fold(
                onSuccess = { latest ->
                    _uiState.update {
                        it.copy(
                            checkingUpdate = false,
                            latestVersion = latest,
                            updateMessage = when {
                                latest.isBlank() -> "Could not read the latest version."
                                installed.isNotBlank() && latest == installed -> "Up to date (v$installed)."
                                installed.isNotBlank() ->
                                    "Latest is v$latest; installed v$installed (pinned v${OpenCodeReleaseVerifier.PINNED_VERSION})."
                                else -> "Latest is v$latest (pinned v${OpenCodeReleaseVerifier.PINNED_VERSION})."
                            },
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            checkingUpdate = false,
                            updateMessage = "Update check failed: ${error.message ?: error.javaClass.simpleName}",
                        )
                    }
                },
            )
        }
    }

    fun clearBanner() {        _uiState.value = _uiState.value.copy(bannerMessage = null)
    }
}
