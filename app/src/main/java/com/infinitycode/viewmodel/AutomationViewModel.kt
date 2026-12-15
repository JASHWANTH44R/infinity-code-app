package com.infinitycode.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.automation.AutomationPolicyEngine
import com.infinitycode.automation.AutomationRuntimeBridge
import com.infinitycode.automation.InfinityAutomationAccessibilityService
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.AutomationLogEntity
import com.infinitycode.data.db.InfinityDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AutomationSettingsUiState(
    val isServiceEnabledInSettings: Boolean = false,
    val isServiceConnected: Boolean = false,
    val isForegroundServiceActive: Boolean = false,
    val isMcpEnabledAndConsented: Boolean = false,
    val sensitivePackages: List<String> = emptyList(),
    val logs: List<AutomationLogEntity> = emptyList(),
    val feedbackMessage: String? = null,
    val errorMessage: String? = null,
)

class AutomationViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsRepo = InstallPreferencesRepository(application)
    private val logDao = InfinityDatabase.getInstance(application).automationLogDao()

    private val _uiState = MutableStateFlow(AutomationSettingsUiState())
    val uiState: StateFlow<AutomationSettingsUiState> = _uiState.asStateFlow()

    init {
        AutomationRuntimeBridge.initialize(application)
        refreshServiceStatus()

        viewModelScope.launch {
            prefsRepo.stateFlow.collect { prefs ->
                AutomationRuntimeBridge.setUserSensitivePackages(prefs.automationSensitivePackages)
                _uiState.update {
                    it.copy(sensitivePackages = prefs.automationSensitivePackages.sorted())
                }
            }
        }

        viewModelScope.launch {
            InfinityAutomationAccessibilityService.connectedFlow.collect { connected ->
                _uiState.update { it.copy(isServiceConnected = connected) }
                refreshServiceStatus()
            }
        }

        viewModelScope.launch {
            AutomationRuntimeBridge.scopeState.collect { scope ->
                _uiState.update {
                    it.copy(
                        isForegroundServiceActive = scope.isForegroundServiceActive,
                        isMcpEnabledAndConsented = scope.mcpServerEnabled && scope.mcpServerConsented,
                    )
                }
            }
        }

        viewModelScope.launch {
            logDao.observeRecent(200).collect { entries ->
                _uiState.update { it.copy(logs = entries) }
            }
        }
    }

    fun refreshServiceStatus() {
        val enabled = InfinityAutomationAccessibilityService.isServiceEnabledInSettings(getApplication())
        val connected = InfinityAutomationAccessibilityService.connectedFlow.value ||
            (AutomationRuntimeBridge.currentDriver()?.isConnected == true)
        _uiState.update {
            it.copy(
                isServiceEnabledInSettings = enabled,
                isServiceConnected = connected,
            )
        }
    }

    fun addSensitivePackage(rawInput: String) {
        val normalized = AutomationPolicyEngine.normalizePackageInput(rawInput)
        if (normalized == null) {
            _uiState.update {
                it.copy(
                    errorMessage = "Enter a valid Android package name (e.g. com.example.bank).",
                    feedbackMessage = null,
                )
            }
            return
        }
        viewModelScope.launch {
            prefsRepo.addAutomationSensitivePackage(normalized)
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    feedbackMessage = "Added '$normalized' to your protected sensitive-app list.",
                )
            }
        }
    }

    fun removeSensitivePackage(pkg: String) {
        viewModelScope.launch {
            prefsRepo.removeAutomationSensitivePackage(pkg)
            _uiState.update {
                it.copy(
                    errorMessage = null,
                    feedbackMessage = "Removed '$pkg' from your protected sensitive-app list.",
                )
            }
        }
    }

    fun clearLogs() {
        viewModelScope.launch {
            logDao.clearAll()
            _uiState.update { it.copy(feedbackMessage = "Cleared Automation audit log.", errorMessage = null) }
        }
    }

    fun dismissMessages() {
        _uiState.update { it.copy(feedbackMessage = null, errorMessage = null) }
    }
}
