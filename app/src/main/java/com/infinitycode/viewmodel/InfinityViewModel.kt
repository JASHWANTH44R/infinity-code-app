package com.infinitycode.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.data.DataLossProtectionManager
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.SuspiciousStartupNotice
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.engine.InstallStateMachine
import com.infinitycode.engine.PersistedInstallReset
import com.infinitycode.engine.persistedReset
import com.infinitycode.model.DevicePreflight
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.LinuxEnvironmentService
import com.infinitycode.service.StartupDiagnosticsSnapshot
import com.infinitycode.service.StartupDiagnosticsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PermissionsUiState(
    val notificationsGranted: Boolean = false,
    val notificationsDeniedOnce: Boolean = false,
    val folderUri: String = "",
    val folderLabel: String = "",
    val backgroundAcknowledged: Boolean = false,
    val ignoringBatteryOptimizations: Boolean = false,
)

class InfinityViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsRepo = InstallPreferencesRepository(application)

    val persistedState: StateFlow<PersistedInstallState> = prefsRepo.stateFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = PersistedInstallState(isLoaded = false),
    )

    val sessionState: StateFlow<InstallSessionUiState> = EnvironmentCoordinator.sessionState
    val runtimeHealth: StateFlow<RuntimeHealthState> = EnvironmentCoordinator.runtimeHealthFlow
    val telemetryState: StateFlow<StartupDiagnosticsSnapshot> = StartupDiagnosticsStore.state

    private val _selectedDistro = MutableStateFlow(LinuxDistro.UBUNTU_24_04)
    val selectedDistro: StateFlow<LinuxDistro> = _selectedDistro.asStateFlow()

    private val _preflight = MutableStateFlow(
        DevicePreflight(
            supportedAbis = Build.SUPPORTED_ABIS.toList(),
            isArm64 = Build.SUPPORTED_ABIS.any { it.equals("arm64-v8a", ignoreCase = true) },
            androidVersion = Build.VERSION.RELEASE ?: "Unknown",
            sdkInt = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            freeStorageBytes = LinuxDistro.UBUNTU_24_04.minFreeBytes,
            requiredStorageBytes = LinuxDistro.UBUNTU_24_04.minFreeBytes,
            hasNetwork = true,
            prootBinaryPath = application.applicationInfo.nativeLibraryDir.orEmpty(),
            hasExecutableProot = true,
            hasExecutableLoader = true,
            arch = com.infinitycode.model.DeviceArch.fromSupportedAbis(Build.SUPPORTED_ABIS.toList()),
        )
    )
    val preflight: StateFlow<DevicePreflight> = _preflight.asStateFlow()

    private val _permissions = MutableStateFlow(PermissionsUiState())
    val permissions: StateFlow<PermissionsUiState> = _permissions.asStateFlow()

    private val _suspiciousStartupNotice = MutableStateFlow<SuspiciousStartupNotice?>(null)
    val suspiciousStartupNotice: StateFlow<SuspiciousStartupNotice?> = _suspiciousStartupNotice.asStateFlow()

    private var lastPreflightDistro: LinuxDistro? = null
    private var launchReconciledOnce: Boolean = false

    private val installStateMachine: InstallStateMachine by lazy {
        InstallStateMachine(
            dao = InfinityDatabase.getInstance(application).installStageDao(),
            filesDir = application.filesDir,
        )
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            if (StartupDiagnosticsStore.state.value.lastExitInfo == null) {
                StartupDiagnosticsStore.recordLastProcessExitInfo(getApplication())
            }
        }
        viewModelScope.launch {
            prefsRepo.stateFlow.collect { state ->
                if (state.isLoaded) {
                    _selectedDistro.value = state.selectedDistro
                    // Skip unnecessary StatFs/binary/network preflight probes on normal post-setup cold launches.
                    if (!state.setupComplete && lastPreflightDistro != state.selectedDistro) {
                        lastPreflightDistro = state.selectedDistro
                        refreshPreflight(state.selectedDistro)
                    }
                    _permissions.value = _permissions.value.copy(
                        folderUri = state.workspaceFolderUri,
                        folderLabel = state.workspaceFolderLabel,
                        backgroundAcknowledged = state.backgroundGuidanceSeen,
                    )
                    if (!launchReconciledOnce) {
                        launchReconciledOnce = true
                        viewModelScope.launch(Dispatchers.IO) {
                            val suspicious = runCatching {
                                DataLossProtectionManager.detectSuspiciousStartupState(
                                    filesDir = getApplication<Application>().filesDir,
                                    persistedState = state,
                                )
                            }.getOrNull()
                            if (suspicious != null && suspicious.signature != state.dismissedSuspiciousStateSignature) {
                                _suspiciousStartupNotice.value = suspicious
                            } else {
                                _suspiciousStartupNotice.value = null
                            }

                            // Disk is the source of truth for the active distro: if the
                            // persisted selection's rootfs is gone (uninstalled) while another
                            // distro remains installed, fall back to the installed one instead
                            // of failing every server start against a missing rootfs directory.
                            val effectiveDistro = InstallStateMachine.resolveInstalledDistro(
                                state.selectedDistro,
                            ) { installStateMachine.hasRealLinuxRootfsOnDisk(it) }
                            if (effectiveDistro != state.selectedDistro) {
                                EnvironmentCoordinator.appendLog(
                                    "INSTALL",
                                    "Selected distro ${state.selectedDistro.displayName} rootfs is missing on disk; " +
                                        "falling back to installed ${effectiveDistro.displayName}.",
                                )
                                prefsRepo.setSelectedDistro(effectiveDistro)
                            }

                            val report = runCatching {
                                installStateMachine.reconcileOnLaunch(
                                    distro = effectiveDistro,
                                    persistedLinuxInstalled = state.linuxInstalled,
                                    persistedOpenCodeInstalled = state.openCodeInstalled,
                                )
                            }.getOrNull()
                            if (report != null) {
                                EnvironmentCoordinator.updateReconciliationState(
                                    interruptedLinuxStage = report.interruptedLinuxStage,
                                    interruptedOpenCodeStage = report.interruptedOpenCodeStage,
                                    mismatchMessage = report.mismatchMessage,
                                )
                                if (report.hasAnyDiskMismatch && !report.mismatchMessage.isNullOrBlank()) {
                                    EnvironmentCoordinator.appendLog("INSTALL", report.mismatchMessage, isError = true)
                                    EnvironmentCoordinator.updateRuntimeHealth { health ->
                                        health.copy(
                                            isServerAlive = false,
                                            lifecyclePhase = OpenCodeLifecyclePhase.FAILED,
                                            lastError = report.mismatchMessage,
                                        )
                                    }
                                    // Disk is the source of truth: drop the stale "installed"
                                    // claims so splash routing self-heals into the matching
                                    // reinstall (Linux, or OpenCode-only) instead of landing
                                    // on a dashboard that can only show FAILED every launch.
                                    when (report.persistedReset) {
                                        PersistedInstallReset.LINUX_AND_OPENCODE ->
                                            prefsRepo.clearLinuxAndOpenCode()
                                        PersistedInstallReset.OPENCODE_ONLY ->
                                            prefsRepo.clearOpenCodeOnly()
                                        PersistedInstallReset.NONE -> Unit
                                    }
                                    return@launch
                                }
                            }
                            if (state.customAgents.isEmpty()) {
                                // Ship the bundled Code Pro agent as a ready custom agent.
                                com.infinitycode.model.BundledOpenCodeAgents
                                    .loadCodeProAgent(getApplication())
                                    ?.let { preset -> prefsRepo.setCustomAgents(listOf(preset)) }
                            }
                            if (state.linuxInstalled && state.openCodeInstalled) {
                                autoStartOpenCodeIfInstalled(effectiveDistro)
                            }
                        }
                    } else if (state.linuxInstalled && state.openCodeInstalled) {
                        autoStartOpenCodeIfInstalled(state.selectedDistro)
                    }
                }
            }
        }
    }

    fun refreshExitInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            StartupDiagnosticsStore.recordLastProcessExitInfo(getApplication())
        }
    }

    fun dismissSuspiciousStartupNotice() {
        val current = _suspiciousStartupNotice.value
        _suspiciousStartupNotice.value = null
        if (current != null) {
            viewModelScope.launch(Dispatchers.IO) {
                prefsRepo.setDismissedSuspiciousStateSignature(current.signature)
            }
        }
    }

    fun autoStartOpenCodeIfInstalled(distro: LinuxDistro = _selectedDistro.value) {
        // OpenCode publishes no 32-bit ARM build; never ask the service to start it there.
        if (!com.infinitycode.model.DeviceArch.fromSupportedAbis(Build.SUPPORTED_ABIS.toList()).isOpenCodeSupported) {
            return
        }
        val state = persistedState.value
        // Wait for persisted state so we never auto-start with a stale default distro (e.g.
        // Ubuntu) before the user's actually-installed distro (e.g. Alpine) is loaded.
        if (!state.isLoaded) return
        if (!state.linuxInstalled || !state.openCodeInstalled) return
        val health = runtimeHealth.value
        if (health.isServerAlive && health.isServiceRunning) return
        if (health.lifecyclePhase == OpenCodeLifecyclePhase.STARTING ||
            health.lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING
        ) {
            return
        }
        if (!EnvironmentCoordinator.tryAcquireProcessAutoStart()) return
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_AUTO_START_SERVER,
            distro,
        )
    }

    fun refreshSystemPermissionChecks() {
        val ctx = getApplication<Application>()
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                ctx,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val pm = ctx.getSystemService(PowerManager::class.java)
        val batteryExempt = pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
        _permissions.value = _permissions.value.copy(
            notificationsGranted = notifGranted,
            ignoringBatteryOptimizations = batteryExempt,
        )
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        _permissions.value = _permissions.value.copy(
            notificationsGranted = granted,
            notificationsDeniedOnce = !granted,
        )
    }

    fun onWorkspaceFolderSelected(uri: Uri) {
        val ctx = getApplication<Application>()
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val label = uri.lastPathSegment?.substringAfterLast(':')?.ifBlank { uri.toString() } ?: uri.toString()
        viewModelScope.launch {
            prefsRepo.setWorkspaceFolder(uri.toString(), label)
        }
    }

    fun acknowledgeBackgroundGuidance() {
        viewModelScope.launch {
            prefsRepo.setBackgroundGuidanceSeen(true)
        }
    }

    fun selectDistro(distro: LinuxDistro) {
        _selectedDistro.value = distro
        refreshPreflight(distro)
        viewModelScope.launch {
            prefsRepo.setSelectedDistro(distro)
        }
    }

    fun setThemeMode(mode: com.infinitycode.model.AppThemeMode) {
        viewModelScope.launch {
            prefsRepo.setThemeMode(mode)
        }
    }

    fun refreshPreflight(distro: LinuxDistro = _selectedDistro.value) {
        viewModelScope.launch(Dispatchers.IO) {
            _preflight.value = DevicePreflightChecker.check(getApplication(), distro)
        }
    }

    fun startLinuxInstall(distro: LinuxDistro = _selectedDistro.value, forceClean: Boolean = false) {
        if (!forceClean && sessionState.value.isLinuxInstalling) {
            return
        }
        refreshPreflight(distro)
        if (forceClean) {
            EnvironmentCoordinator.resetLinuxInstallState()
        }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_INSTALL_LINUX,
            distro,
            forceClean = forceClean,
        )
    }

    fun startOpenCodeInstall(distro: LinuxDistro = _selectedDistro.value, forceClean: Boolean = false) {
        if (!forceClean && sessionState.value.isOpenCodeInstalling) {
            return
        }
        if (forceClean) {
            EnvironmentCoordinator.resetOpenCodeInstallState()
        }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_INSTALL_OPENCODE,
            distro,
            forceClean = forceClean,
        )
    }

    fun cancelActiveInstall() {
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_CANCEL_ACTIVE)
    }

    fun startOpenCodeServer(distro: LinuxDistro = _selectedDistro.value) {
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_START_SERVER, distro)
    }

    fun restartOpenCodeServer(distro: LinuxDistro = _selectedDistro.value) {
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_RESTART_SERVER, distro)
    }

    fun repairOpenCode(distro: LinuxDistro = _selectedDistro.value) {
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_REPAIR_OPENCODE, distro)
    }

    fun updateOpenCode(distro: LinuxDistro = _selectedDistro.value) {
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_UPDATE_OPENCODE, distro)
    }

    fun stopOpenCodeServer() {
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_STOP_SERVER)
    }

    fun probeHealthNow() {
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_HEALTH_CHECK)
    }

    fun runMilestone0Diagnostics() {
        LinuxEnvironmentService.sendAction(getApplication(), LinuxEnvironmentService.ACTION_RUN_DIAGNOSTICS)
    }

    fun uninstallOpenCodeOnly() {
        EnvironmentCoordinator.resetOpenCodeInstallState()
        viewModelScope.launch { prefsRepo.clearOpenCodeOnly() }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_UNINSTALL_OPENCODE,
            _selectedDistro.value,
        )
    }

    fun uninstallLinuxAndReset() {
        EnvironmentCoordinator.resetLinuxInstallState()
        EnvironmentCoordinator.finishLinuxInstall(null)
        viewModelScope.launch { prefsRepo.clearLinuxAndOpenCode() }
        LinuxEnvironmentService.sendAction(
            getApplication(),
            LinuxEnvironmentService.ACTION_UNINSTALL_LINUX,
            _selectedDistro.value,
        )
    }

    fun buildFeasibilityMarkdown(): String {
        val pf = _preflight.value
        val targetSdk = getApplication<Application>().applicationInfo.targetSdkVersion
        return EnvironmentCoordinator.buildMarkdownFeasibilityReport(
            deviceModel = pf.deviceModel,
            androidVersion = pf.androidVersion,
            sdkInt = pf.sdkInt,
            abis = pf.supportedAbis,
            targetSdk = targetSdk,
        )
    }
}
