package com.infinitycode.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.InstalledPluginEntity
import com.infinitycode.engine.ManifestValidationResult
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.PluginManagerEngine
import com.infinitycode.engine.PluginManifest
import com.infinitycode.engine.ProotRunner
import com.infinitycode.service.EnvironmentCoordinator
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class PluginManagerUiState(
    val installedPlugins: List<InstalledPluginEntity> = emptyList(),
    val discoveredManifests: List<PluginManifest> = emptyList(),
    val catalogSourceUrl: String = "",
    val validationWarnings: List<String> = emptyList(),
    val isFetching: Boolean = false,
    val isInstallingId: String? = null,
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
)

class PluginViewModel(application: Application) : AndroidViewModel(application) {

    private val db = InfinityDatabase.getInstance(application)
    private val dao = db.pluginDao()
    private val prefsRepo = InstallPreferencesRepository(application)
    private val prootRunner = ProotRunner(application)
    private val openCodeClient = OpenCodeClient()
    private val engine = PluginManagerEngine()

    private val _uiState = MutableStateFlow(PluginManagerUiState())
    val uiState: StateFlow<PluginManagerUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            dao.observeAll().collect { list ->
                _uiState.update { it.copy(installedPlugins = list) }
            }
        }
    }

    fun fetchCatalogFromUrl(url: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isFetching = true,
                    catalogSourceUrl = url.trim(),
                    errorMessage = null,
                    bannerMessage = null,
                    validationWarnings = emptyList(),
                )
            }
            try {
                val (manifests, warnings) = engine.fetchCatalogOrManifest(url)
                _uiState.update {
                    it.copy(
                        isFetching = false,
                        discoveredManifests = manifests,
                        validationWarnings = warnings,
                        bannerMessage = if (manifests.isEmpty()) {
                            "No valid plugin manifests found at that URL."
                        } else {
                            "Loaded ${manifests.size} validated manifest(s) from ${url.trim()}."
                        },
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isFetching = false,
                        discoveredManifests = emptyList(),
                        errorMessage = t.message ?: "Failed fetching plugin manifest/catalog.",
                    )
                }
            }
        }
    }

    fun importRawManifestJson(rawJson: String) {
        when (val res = PluginManagerEngine.validateManifestJson(rawJson)) {
            is ManifestValidationResult.Valid -> {
                _uiState.update { state ->
                    val merged = state.discoveredManifests.filterNot { it.id == res.manifest.id } + res.manifest
                    state.copy(
                        discoveredManifests = merged,
                        errorMessage = null,
                        bannerMessage = "Validated local manifest '${res.manifest.name}' v${res.manifest.version}. Review permissions before installing.",
                    )
                }
            }
            is ManifestValidationResult.Invalid -> {
                _uiState.update { it.copy(errorMessage = res.reason) }
            }
        }
    }

    fun installOrUpdateApproved(manifest: PluginManifest, permissionsApproved: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isInstallingId = manifest.id, errorMessage = null, bannerMessage = null) }
            try {
                val existing = dao.getById(manifest.id)
                val pluginsDir = pluginsRootDirectory()
                val outcome = engine.installOrUpdatePlugin(
                    manifest = manifest,
                    permissionsApprovedByUser = permissionsApproved,
                    sourceUrl = _uiState.value.catalogSourceUrl.ifBlank { manifest.downloadUrl },
                    pluginsRootDir = pluginsDir,
                    existingConfigJson = existing?.configJson ?: "{}",
                )
                dao.upsert(outcome.entity)
                syncPluginsToOpenCodeConfig()
                _uiState.update {
                    it.copy(
                        isInstallingId = null,
                        bannerMessage = "Installed ${manifest.name} v${manifest.version} (SHA-256 verified).",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isInstallingId = null,
                        errorMessage = t.message ?: "Plugin installation failed.",
                    )
                }
            }
        }
    }

    fun togglePluginEnabled(pluginId: String, enabled: Boolean) {
        viewModelScope.launch {
            val existing = dao.getById(pluginId) ?: return@launch
            dao.upsert(existing.copy(enabled = enabled, updatedAtMs = System.currentTimeMillis()))
            syncPluginsToOpenCodeConfig()
        }
    }

    fun updatePluginConfigJson(pluginId: String, configJson: String) {
        viewModelScope.launch {
            val trimmed = configJson.trim().ifBlank { "{}" }
            val valid = runCatching { JSONObject(trimmed) }.isSuccess
            if (!valid) {
                _uiState.update { it.copy(errorMessage = "Plugin configuration must be a valid JSON object.") }
                return@launch
            }
            val existing = dao.getById(pluginId) ?: return@launch
            dao.upsert(existing.copy(configJson = trimmed, updatedAtMs = System.currentTimeMillis()))
            syncPluginsToOpenCodeConfig()
            _uiState.update { it.copy(bannerMessage = "Updated configuration for ${existing.name}.", errorMessage = null) }
        }
    }

    fun uninstallPlugin(pluginId: String) {
        viewModelScope.launch {
            val existing = dao.getById(pluginId)
            withContext(Dispatchers.IO) {
                engine.uninstallPluginFiles(pluginsRootDirectory(), pluginId)
            }
            dao.deleteById(pluginId)
            syncPluginsToOpenCodeConfig()
            _uiState.update { it.copy(bannerMessage = "Uninstalled ${existing?.name ?: pluginId}.") }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(bannerMessage = null, errorMessage = null) }
    }

    private suspend fun pluginsRootDirectory(): File {
        val prefs = prefsRepo.getSnapshot()
        val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
        return if (rootfs.exists()) {
            File(rootfs, "root/.config/opencode/plugins")
        } else {
            File(getApplication<Application>().filesDir, "plugins")
        }
    }

    private suspend fun syncPluginsToOpenCodeConfig() = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = prefsRepo.getSnapshot()
            val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
            if (rootfs.exists()) {
                val enabledPlugins = dao.getAll().filter { it.enabled }
                val enabledSpecs = enabledPlugins
                    .map { "file:///root/.config/opencode/plugins/${it.id}/${File(it.installedPath).name}" }
                val enabledOptions = enabledPlugins.associate { plugin ->
                    "file:///root/.config/opencode/plugins/${plugin.id}/${File(plugin.installedPath).name}" to plugin.configJson
                }
                openCodeClient.writeOpenCodeConfig(
                    rootfsDir = rootfs,
                    providers = db.providerDao().getAll(),
                    enabledPluginSpecs = enabledSpecs,
                    enabledPluginOptions = enabledOptions,
                )
                // Make enable/disable/install/uninstall visible without forcing a full OpenCode restart.
                val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
                if (health.isServerAlive) {
                    val password = prefsRepo.ensureServerPassword()
                    openCodeClient.reloadConfig(port = health.port, password = password)
                }
            }
        }
    }
}
