package com.infinitycode.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.data.DataLossProtectionManager
import com.infinitycode.data.DistroDataSummary
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.DistroEnvironmentSnapshot
import com.infinitycode.engine.LinuxEnvironmentManager
import com.infinitycode.engine.StorageOverviewSnapshot
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.LogEntry
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.LinuxEnvironmentService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LinuxEnvironmentUiState(
    val selectedDistro: LinuxDistro = LinuxDistro.UBUNTU_24_04,
    val distros: List<DistroEnvironmentSnapshot> = emptyList(),
    val distroDataSummaries: Map<LinuxDistro, DistroDataSummary> = emptyMap(),
    val storage: StorageOverviewSnapshot = StorageOverviewSnapshot(
        freeBytes = 0L,
        totalDistrosUsedBytes = 0L,
        isLowStorageForSelected = false,
        requiredBytesForSelected = LinuxDistro.UBUNTU_24_04.minFreeBytes,
    ),
    val runtimeHealth: RuntimeHealthState = RuntimeHealthState(),
    val runtimeDesiredRunning: Boolean = false,
    val customEnvVars: Map<String, String> = emptyMap(),
    val logs: List<LogEntry> = emptyList(),
    val isRefreshing: Boolean = false,
    val statusBanner: String? = null,
    val errorMessage: String? = null,
)

class LinuxEnvironmentViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsRepo = InstallPreferencesRepository(application)

    private val _uiState = MutableStateFlow(LinuxEnvironmentUiState())
    val uiState: StateFlow<LinuxEnvironmentUiState> = _uiState.asStateFlow()

    private var lastInspectedDistro: LinuxDistro? = null

    init {
        viewModelScope.launch {
            combine(
                prefsRepo.stateFlow,
                EnvironmentCoordinator.runtimeHealthFlow,
            ) { prefs, health ->
                Pair(prefs, health)
            }.collect { (prefs, health) ->
                if (prefs.isLoaded) {
                    _uiState.update { state ->
                        state.copy(
                            selectedDistro = prefs.selectedDistro,
                            runtimeHealth = health,
                            runtimeDesiredRunning = prefs.runtimeDesiredRunning,
                            customEnvVars = prefs.customEnvVars,
                        )
                    }
                    if (lastInspectedDistro != prefs.selectedDistro) {
                        lastInspectedDistro = prefs.selectedDistro
                        refreshStorageAndDistros(prefs.selectedDistro)
                    }
                }
            }
        }
    }

    fun refreshStorageAndDistros(selectedDistro: LinuxDistro = _uiState.value.selectedDistro) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            val (distros, storage, summaries) = withContext(Dispatchers.IO) {
                val (inspectedDistros, overview) = LinuxEnvironmentManager.inspectAll(
                    filesDir = ctx.filesDir,
                    cacheDir = ctx.cacheDir,
                    selectedDistro = selectedDistro,
                )
                val inv = DataLossProtectionManager.inspectInventory(
                    filesDir = ctx.filesDir,
                    selectedDistro = selectedDistro,
                    savedProviderKeysCount = 0,
                    chatSessionsCount = 0,
                    mcpServersCount = 0,
                    pluginsCount = 0,
                    freeDeviceBytes = overview.freeBytes,
                )
                Triple(inspectedDistros, overview, inv.perDistro)
            }
            _uiState.update {
                it.copy(
                    distros = distros,
                    distroDataSummaries = summaries,
                    storage = storage,
                    isRefreshing = false,
                )
            }
        }
    }

    fun triggerProcessDeathRecoveryCheck() {
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_RECOVER_RUNTIME,
        )
    }

    fun selectActiveDistro(distro: LinuxDistro) {
        viewModelScope.launch {
            prefsRepo.setSelectedDistro(distro)
            refreshStorageAndDistros(distro)
            _uiState.update { it.copy(statusBanner = "Active distro set to ${distro.displayName} ${distro.versionLabel}.") }
        }
    }

    fun startRuntime(distro: LinuxDistro = _uiState.value.selectedDistro) {
        _uiState.update { it.copy(errorMessage = null, statusBanner = "Starting ${distro.displayName} + OpenCode…") }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_START_SERVER,
            distro,
        )
    }

    fun stopRuntime() {
        _uiState.update { it.copy(errorMessage = null, statusBanner = "Stopping Linux/OpenCode runtime…") }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_STOP_SERVER,
        )
    }

    fun restartRuntime(distro: LinuxDistro = _uiState.value.selectedDistro) {
        _uiState.update { it.copy(errorMessage = null, statusBanner = "Restarting ${distro.displayName} runtime…") }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_RESTART_SERVER,
            distro,
        )
    }

    fun runHealthCheck() {
        _uiState.update { it.copy(errorMessage = null, statusBanner = "Probing 127.0.0.1:4096 health…") }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_HEALTH_CHECK,
        )
    }

    fun repairDistro(distro: LinuxDistro) {
        val free = _uiState.value.storage.freeBytes
        if (free > 0L && free < LinuxEnvironmentManager.MIN_FREE_FOR_REPAIR_BYTES) {
            _uiState.update {
                it.copy(
                    errorMessage = "Low storage: need at least ${LinuxEnvironmentManager.MIN_FREE_FOR_REPAIR_BYTES / (1024 * 1024)} MB free before repairing ${distro.displayName}.",
                )
            }
            return
        }
        _uiState.update { it.copy(errorMessage = null, statusBanner = "Repairing ${distro.displayName} (preserving /root/workspace)…") }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_REPAIR_LINUX,
            distro,
        )
    }

    fun runPackageUpdate(distro: LinuxDistro) {
        val free = _uiState.value.storage.freeBytes
        if (free > 0L && free < LinuxEnvironmentManager.MIN_FREE_FOR_PKG_UPDATE_BYTES) {
            _uiState.update {
                it.copy(
                    errorMessage = "Low storage: need at least ${LinuxEnvironmentManager.MIN_FREE_FOR_PKG_UPDATE_BYTES / (1024 * 1024)} MB free to run package updates.",
                )
            }
            return
        }
        _uiState.update { it.copy(errorMessage = null, statusBanner = "Running package update in ${distro.displayName}…") }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_PACKAGE_UPDATE,
            distro,
        )
    }

    fun uninstallDistro(distro: LinuxDistro) {
        _uiState.update { it.copy(errorMessage = null, statusBanner = "Uninstalling ${distro.displayName}…") }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_UNINSTALL_LINUX,
            distro,
        )
        viewModelScope.launch {
            refreshStorageAndDistros()
        }
    }

    fun reinstallDistro(distro: LinuxDistro, onNavigateToInstaller: () -> Unit) {
        val free = _uiState.value.storage.freeBytes
        val distroUsed = _uiState.value.distros.firstOrNull { it.distro == distro }?.totalUsedBytes ?: 0L
        val effectiveFreeAfterWipe = free + distroUsed
        if (free > 0L && effectiveFreeAfterWipe < distro.minFreeBytes) {
            val needMb = distro.minFreeBytes / (1024 * 1024)
            val availMb = effectiveFreeAfterWipe / (1024 * 1024)
            _uiState.update {
                it.copy(
                    errorMessage = "Low storage for reinstall: ${availMb} MB available (including reclaimed rootfs), need ${needMb} MB.",
                )
            }
            return
        }
        _uiState.update { it.copy(selectedDistro = distro, errorMessage = null) }
        viewModelScope.launch {
            prefsRepo.setSelectedDistro(distro)
        }
        EnvironmentCoordinator.resetLinuxInstallState()
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_INSTALL_LINUX,
            distro,
            forceClean = true,
        )
        onNavigateToInstaller()
    }

    fun saveEnvVar(rawKey: String, rawValue: String) {
        val key = rawKey.trim()
        val error = LinuxEnvironmentManager.validateEnvVarKey(key)
        if (error != null) {
            _uiState.update { it.copy(errorMessage = error) }
            return
        }
        viewModelScope.launch {
            prefsRepo.setCustomEnvVar(key, rawValue)
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    statusBanner = "Saved environment variable $key (restart runtime or open new terminal to apply).",
                )
            }
        }
    }

    fun deleteEnvVar(key: String) {
        viewModelScope.launch {
            prefsRepo.removeCustomEnvVar(key)
            _uiState.update { it.copy(statusBanner = "Removed environment variable $key.") }
        }
    }

    fun clearLogs() {
        EnvironmentCoordinator.clearLogs()
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null, errorMessage = null) }
    }
}
