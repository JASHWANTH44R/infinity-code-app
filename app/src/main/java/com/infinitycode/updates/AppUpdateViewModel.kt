package com.infinitycode.updates

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.BuildConfig
import com.infinitycode.data.InstallPreferencesRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AppUpdateUiState(
    val isDebugBuild: Boolean = BuildConfig.DEBUG,
    val isChecking: Boolean = false,
    val betaUpdatesEnabled: Boolean = false,
    val currentVersionName: String = BuildConfig.VERSION_NAME,
    val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    val lastCheckedAtMs: Long = 0L,
    val availableRelease: AppRelease? = null,
    val isMandatory: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val isDownloading: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val progressPercent: Int = 0,
    val needsInstallPermission: Boolean = false,
    val downloadedApkPath: String? = null,
    val installerOpened: Boolean = false,
    val dismissedVersionCode: Int? = null,
) {
    val showUpdateDialog: Boolean
        get() {
            val release = availableRelease ?: return false
            if (isMandatory) return true
            return dismissedVersionCode != release.versionCode
        }
}

class AppUpdateViewModel(application: Application) : AndroidViewModel(application) {
    private val prefsRepo = InstallPreferencesRepository(application.applicationContext)
    private val repository = UpdateRepository(
        prefsRepo = prefsRepo,
        isDebugBuild = BuildConfig.DEBUG,
    )

    private val _uiState = MutableStateFlow(AppUpdateUiState())
    val uiState: StateFlow<AppUpdateUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val beta = repository.isBetaEnabled()
            val lastChecked = repository.lastCheckedAtMs()
            _uiState.update { it.copy(betaUpdatesEnabled = beta, lastCheckedAtMs = lastChecked) }
        }
        // On launch, release builds check once automatically. Debug builds never check.
        if (!BuildConfig.DEBUG) {
            checkForUpdates()
        }
    }

    fun checkForUpdates() {
        if (_uiState.value.isChecking) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isChecking = true,
                    errorMessage = null,
                    statusMessage = if (it.isDebugBuild) it.statusMessage else "Checking for updates…",
                    dismissedVersionCode = null,
                )
            }
            val result = repository.checkForUpdates()
            _uiState.update { state ->
                when (result) {
                    is UpdateCheckResult.DisabledDebug -> state.copy(
                        isChecking = false,
                        statusMessage = result.message,
                        errorMessage = null,
                    )
                    is UpdateCheckResult.Failure -> state.copy(
                        isChecking = false,
                        lastCheckedAtMs = result.lastCheckedAtMs,
                        betaUpdatesEnabled = result.betaEnabled,
                        statusMessage = null,
                        errorMessage = result.message,
                    )
                    is UpdateCheckResult.UpToDate -> state.copy(
                        isChecking = false,
                        lastCheckedAtMs = result.lastCheckedAtMs,
                        betaUpdatesEnabled = result.betaEnabled,
                        availableRelease = null,
                        isMandatory = false,
                        downloadedApkPath = null,
                        needsInstallPermission = false,
                        installerOpened = false,
                        progressPercent = 0,
                        downloadedBytes = 0L,
                        totalBytes = 0L,
                        errorMessage = null,
                        statusMessage = "You're on the latest version (${result.currentVersionName}).",
                    )
                    is UpdateCheckResult.UpdateAvailable -> {
                        val sameVersion = state.availableRelease?.versionCode == result.release.versionCode
                        state.copy(
                            isChecking = false,
                            lastCheckedAtMs = result.lastCheckedAtMs,
                            betaUpdatesEnabled = result.betaEnabled,
                            availableRelease = result.release,
                            isMandatory = result.mandatory,
                            errorMessage = null,
                            statusMessage = if (result.mandatory) {
                                "Required update available: v${result.release.versionName}."
                            } else {
                                "Update available: v${result.release.versionName} (${result.release.versionCode})."
                            },
                            downloadedApkPath = if (sameVersion) state.downloadedApkPath else null,
                            needsInstallPermission = if (sameVersion) state.needsInstallPermission else false,
                            installerOpened = if (sameVersion) state.installerOpened else false,
                            progressPercent = if (sameVersion) state.progressPercent else 0,
                            downloadedBytes = if (sameVersion) state.downloadedBytes else 0L,
                            totalBytes = if (sameVersion) state.totalBytes else 0L,
                        )
                    }
                }
            }
        }
    }

    fun setBetaUpdatesEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setBetaEnabled(enabled)
            _uiState.update { it.copy(betaUpdatesEnabled = enabled) }
            checkForUpdates()
        }
    }

    fun dismissUpdateDialog() {
        val state = _uiState.value
        if (state.isMandatory) return
        val release = state.availableRelease ?: return
        _uiState.update { it.copy(dismissedVersionCode = release.versionCode) }
    }

    fun downloadAndInstallUpdate() {
        val state = _uiState.value
        val release = state.availableRelease ?: return
        if (state.isDownloading) return
        viewModelScope.launch {
            val app = getApplication<Application>()
            var apkFile = state.downloadedApkPath
                ?.let { File(it) }
                ?.takeIf { it.exists() && it.length() > 0L }
            if (apkFile == null) {
                _uiState.update {
                    it.copy(
                        isDownloading = true,
                        errorMessage = null,
                        needsInstallPermission = false,
                        installerOpened = false,
                        downloadedBytes = 0L,
                        totalBytes = release.fileSizeBytes,
                        progressPercent = 0,
                        statusMessage = "Downloading update…",
                    )
                }
                val result = AppUpdateDownloader.downloadAndVerify(app, release) { downloaded, total ->
                    val percent = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                    _uiState.update {
                        it.copy(
                            downloadedBytes = downloaded,
                            totalBytes = total,
                            progressPercent = percent,
                        )
                    }
                }
                val downloaded = result.getOrElse { error ->
                    _uiState.update {
                        it.copy(
                            isDownloading = false,
                            needsInstallPermission = false,
                            errorMessage = error.message ?: "Update download failed.",
                            statusMessage = null,
                        )
                    }
                    return@launch
                }
                apkFile = downloaded
                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        downloadedApkPath = downloaded.absolutePath,
                        progressPercent = 100,
                        statusMessage = "Download verified (SHA-256). Opening Android installer…",
                    )
                }
            }
            when (val handoff = AppUpdateDownloader.handOffToSystemInstaller(app, apkFile)) {
                is AppUpdateDownloader.InstallHandoffResult.Launched -> _uiState.update {
                    it.copy(
                        needsInstallPermission = false,
                        installerOpened = true,
                        errorMessage = null,
                        statusMessage = "System installer opened. Confirm the update there.",
                    )
                }
                AppUpdateDownloader.InstallHandoffResult.NeedsInstallPermission -> _uiState.update {
                    it.copy(
                        needsInstallPermission = true,
                        installerOpened = false,
                        errorMessage = null,
                        statusMessage = "Allow \"Install unknown apps\" for Infinity Code, then return and tap Install update again.",
                    )
                }
                is AppUpdateDownloader.InstallHandoffResult.Failed -> _uiState.update {
                    it.copy(
                        installerOpened = false,
                        statusMessage = null,
                        errorMessage = handoff.message,
                    )
                }
            }
        }
    }

    fun openInstallPermissionSettings() {
        val launched = AppUpdateDownloader.openInstallPermissionSettings(getApplication())
        _uiState.update {
            if (launched) {
                it.copy(
                    statusMessage = "Opened Android's \"Install unknown apps\" settings. Enable it for Infinity Code, then return and tap Install update.",
                    errorMessage = null,
                )
            } else {
                it.copy(errorMessage = "Could not open the \"Install unknown apps\" settings screen.")
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, statusMessage = null) }
    }
}
