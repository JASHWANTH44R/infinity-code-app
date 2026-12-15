package com.infinitycode.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.BuildConfig
import com.infinitycode.data.DataLossInventory
import com.infinitycode.data.DataLossProtectionManager
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.ProjectsZipExportResult
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.engine.LinuxEnvironmentManager
import com.infinitycode.engine.McpEngine
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.ProotRunner
import com.infinitycode.engine.WorkspacePathGuard
import com.infinitycode.model.AppThemeMode
import com.infinitycode.security.KeystoreSecretStore
import com.infinitycode.security.LogRedactor
import com.infinitycode.security.SecretStore
import com.infinitycode.service.EnvironmentCoordinator
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsStorageBreakdown(
    val linuxRootfsBytes: Long = 0L,
    val downloadCacheBytes: Long = 0L,
    val otherCacheBytes: Long = 0L,
    val freeDeviceBytes: Long = 0L,
) {
    val totalCacheBytes: Long get() = downloadCacheBytes + otherCacheBytes
}

data class OpenSourceLicenseNotice(
    val name: String,
    val license: String,
    val summary: String,
)

data class SettingsUiState(
    val storage: SettingsStorageBreakdown = SettingsStorageBreakdown(),
    val dataLossInventory: DataLossInventory = DataLossInventory(),
    val isRefreshingInventory: Boolean = false,
    val isExportingProjects: Boolean = false,
    val exportProgressLabel: String = "",
    val lastExportResult: ProjectsZipExportResult? = null,
    val isBusy: Boolean = false,
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
    val appVersionName: String = BuildConfig.VERSION_NAME,
    val appVersionCode: Int = BuildConfig.VERSION_CODE,
)

class SettingsViewModel(
    application: Application,
) : AndroidViewModel(application) {

    companion object {
        val OPEN_SOURCE_LICENSES: List<OpenSourceLicenseNotice> = listOf(
            OpenSourceLicenseNotice(
                name = "PRoot (v5.1.107.104 — Bundled Native Binary)",
                license = "GPL-2.0-or-later",
                summary = "Unprivileged chroot/bind-mount execution via ptrace (libproot.so, libproot-loader.so, libproot-loader32.so). Executed as a standalone child process, not linked into JVM. Source: https://github.com/termux/proot · Origin: Termux proot .deb (packages.termux.dev).",
            ),
            OpenSourceLicenseNotice(
                name = "talloc / libtalloc (v2.5.0 — Bundled Native Library)",
                license = "LGPL-3.0-or-later",
                summary = "Hierarchical memory allocator used by PRoot (libtalloc.so). Source: https://talloc.samba.org/ & https://github.com/termux/termux-packages · Origin: Termux libtalloc .deb (packages.termux.dev).",
            ),
            OpenSourceLicenseNotice(
                name = "libandroid-shmem (v0.7 — Bundled Native Library)",
                license = "Apache-2.0",
                summary = "SysV shared memory emulation for Android (libandroid-shmem.so). Source: https://github.com/termux/libandroid-shmem · Origin: Termux libandroid-shmem .deb (packages.termux.dev).",
            ),
            OpenSourceLicenseNotice(
                name = "Rosemoe Sora Editor (v0.24.7 — Bundled Maven Library)",
                license = "LGPL-2.1",
                summary = "Android code editor with syntax highlighting, search/replace, and undo/redo (io.github.rosemoe:editor:0.24.7). Linked into APK DEX; LGPL-2.1 terms apply. Source: https://github.com/Rosemoe/sora-editor.",
            ),
            OpenSourceLicenseNotice(
                name = "OkHttp & Okio (v4.12.0)",
                license = "Apache-2.0",
                summary = "HTTP/1.1, HTTP/2, SSE streaming, and resumable Range download networking. Source: https://github.com/square/okhttp.",
            ),
            OpenSourceLicenseNotice(
                name = "AndroidX Jetpack (Compose BOM 2025.05.00, Room 2.7.1, Lifecycle 2.9.0, Navigation 2.9.0, DataStore 1.1.7)",
                license = "Apache-2.0",
                summary = "Material Design 3 UI, local SQLite persistence, preferences storage, SAF DocumentFile, and navigation. Source: https://cs.android.com/androidx/platform/frameworks/support.",
            ),
            OpenSourceLicenseNotice(
                name = "Kotlin (v2.4.21) & Kotlinx Coroutines (v1.10.2)",
                license = "Apache-2.0",
                summary = "Kotlin standard library, structured concurrency, and Flows. Source: https://github.com/JetBrains/kotlin.",
            ),
            OpenSourceLicenseNotice(
                name = "Ubuntu Base 24.04.5 LTS (Downloaded Software)",
                license = "Multiple Open-Source Licenses",
                summary = "Official minimal ARM64 rootfs downloaded at runtime from cdimages.ubuntu.com with live SHA256SUMS verification. Policy: https://ubuntu.com/legal/intellectual-property-policy.",
            ),
            OpenSourceLicenseNotice(
                name = "Alpine Linux Minirootfs (Experimental — Downloaded Software)",
                license = "MIT & Multiple Open-Source Licenses",
                summary = "Official minimal Alpine rootfs downloaded at runtime from dl-cdn.alpinelinux.org with .sha256 verification. Website: https://alpinelinux.org/.",
            ),
            OpenSourceLicenseNotice(
                name = "OpenCode (v2.4.5 Pinned — Downloaded Software)",
                license = "MIT",
                summary = "Local AI coding engine downloaded at runtime from opencode.ai with pinned SHA-256 verification (anomalyco/homebrew-tap opencode-v2.rb). Source: https://github.com/anomalyco/opencode.",
            ),
        )
    }

    private val appContext = application.applicationContext
    private val prefsRepo = InstallPreferencesRepository(appContext)
    private val db = InfinityDatabase.getInstance(appContext)
    private val secretStore: SecretStore = KeystoreSecretStore()
    private val openCodeClient = OpenCodeClient()
    private val prootRunner = ProotRunner(appContext)
    private val announcementPushManager = com.infinitycode.announcements.AnnouncementPushManager(appContext)

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        announcementPushManager.ensureNotificationChannel()
        viewModelScope.launch(Dispatchers.IO) {
            val snapshot = prefsRepo.getSnapshot()
            announcementPushManager.syncTopicSubscription(snapshot.pushAnnouncementsEnabled)
        }
        refreshStorage()
    }

    fun dismissMessages() {
        _uiState.update { it.copy(bannerMessage = null, errorMessage = null) }
    }

    fun clearExportResult() {
        _uiState.update { it.copy(lastExportResult = null, exportProgressLabel = "") }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch { prefsRepo.setThemeMode(mode) }
    }

    fun setEditorFontSizeSp(sizeSp: Int) {
        viewModelScope.launch { prefsRepo.setEditorFontSizeSp(sizeSp) }
    }

    fun setTerminalFontSizeSp(sizeSp: Int) {
        viewModelScope.launch { prefsRepo.setTerminalFontSizeSp(sizeSp) }
    }

    fun setUseIdeTerminal(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setUseIdeTerminal(enabled) }
    }

    fun setUseIdeEditor(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setUseIdeEditor(enabled) }
    }

    fun setModelPickerProviderId(providerId: String) {
        viewModelScope.launch { prefsRepo.setModelPickerProviderId(providerId) }
    }

    fun setAnalysisAcknowledged(acknowledged: Boolean) {
        viewModelScope.launch { prefsRepo.setAnalysisAcknowledged(acknowledged) }
    }

    fun setResponseTimeoutSec(seconds: Int) {
        viewModelScope.launch { prefsRepo.setResponseTimeoutSec(seconds) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setHapticsEnabled(enabled) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setNotificationsEnabled(enabled) }
    }

    fun setAnnouncementBannersEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setAnnouncementBannersEnabled(enabled) }
    }

    fun setPushAnnouncementsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setPushAnnouncementsEnabled(enabled)
            announcementPushManager.syncTopicSubscription(enabled)
        }
    }

    fun onPushPermissionResult(granted: Boolean) {
        viewModelScope.launch {
            prefsRepo.setPushPermissionAsked(true)
            if (granted) {
                prefsRepo.setPushAnnouncementsEnabled(true)
                announcementPushManager.syncTopicSubscription(true)
                _uiState.update {
                    it.copy(
                        bannerMessage = "Subscribed to public 'announcements' topic (no login or personal data sent).",
                        errorMessage = null,
                    )
                }
            } else {
                // Keep in-app banners enabled if POST_NOTIFICATIONS is denied
                prefsRepo.setPushAnnouncementsEnabled(false)
                prefsRepo.setAnnouncementBannersEnabled(true)
                announcementPushManager.syncTopicSubscription(false)
                _uiState.update {
                    it.copy(
                        bannerMessage = "Push notifications declined — in-app announcement banners remain active.",
                        errorMessage = null,
                    )
                }
            }
        }
    }

    fun refreshStorage() {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isRefreshingInventory = true) }
            val persisted = prefsRepo.getSnapshot()
            val (distros, overview) = LinuxEnvironmentManager.inspectAll(
                filesDir = appContext.filesDir,
                cacheDir = appContext.cacheDir,
                selectedDistro = persisted.selectedDistro,
            )
            val rootfsBytes = distros.sumOf { it.storageUsedBytes }
            val downloadsDir = File(appContext.cacheDir, "downloads")
            val downloadCacheBytes = if (downloadsDir.exists()) {
                LinuxEnvironmentManager.computeDirectoryBytesSafe(downloadsDir)
            } else 0L
            val totalCacheBytes = if (appContext.cacheDir.exists()) {
                LinuxEnvironmentManager.computeDirectoryBytesSafe(appContext.cacheDir)
            } else 0L
            val otherCache = (totalCacheBytes - downloadCacheBytes).coerceAtLeast(0L)
            val freeBytes = overview.freeBytes.takeIf { it > 0L }
                ?: WorkspacePathGuard.availableBytes(appContext.filesDir)
                ?: 0L

            val providersCount = runCatching {
                db.providerDao().getAll().count { it.encryptedApiKey.isNotBlank() }
            }.getOrDefault(0)
            val chatCount = runCatching { db.chatDao().countAllSessions() }.getOrDefault(0)
            val mcpCount = runCatching { db.mcpServerDao().getAll().size }.getOrDefault(0)
            val pluginsCount = runCatching { db.pluginDao().getAll().size }.getOrDefault(0)

            val inventory = DataLossProtectionManager.inspectInventory(
                filesDir = appContext.filesDir,
                selectedDistro = persisted.selectedDistro,
                savedProviderKeysCount = providersCount,
                chatSessionsCount = chatCount,
                mcpServersCount = mcpCount,
                pluginsCount = pluginsCount,
                freeDeviceBytes = freeBytes,
            )

            _uiState.update {
                it.copy(
                    isRefreshingInventory = false,
                    storage = SettingsStorageBreakdown(
                        linuxRootfsBytes = rootfsBytes,
                        downloadCacheBytes = downloadCacheBytes,
                        otherCacheBytes = otherCache,
                        freeDeviceBytes = freeBytes,
                    ),
                    dataLossInventory = inventory,
                )
            }
        }
    }

    fun exportAllProjectsToZip(destinationUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update {
                it.copy(
                    isExportingProjects = true,
                    exportProgressLabel = "Preparing project archive…",
                    lastExportResult = null,
                    errorMessage = null,
                )
            }
            val persisted = prefsRepo.getSnapshot()
            val result = DataLossProtectionManager.exportProjectsToSafUri(
                context = appContext,
                destinationUri = destinationUri,
                filesDir = appContext.filesDir,
                selectedDistro = persisted.selectedDistro,
                onProgress = { filesExported, currentEntry ->
                    _uiState.update {
                        it.copy(exportProgressLabel = "Exported $filesExported files ($currentEntry)")
                    }
                },
            )
            _uiState.update {
                it.copy(
                    isExportingProjects = false,
                    exportProgressLabel = "",
                    lastExportResult = result,
                    bannerMessage = if (result.success) {
                        val sizeStr = com.infinitycode.engine.DevicePreflightChecker.formatBytes(result.zipBytes)
                        "Exported ${result.projectsExported} project(s) (${result.filesExported} files, $sizeStr) to ZIP."
                    } else null,
                    errorMessage = if (!result.success) result.error else null,
                )
            }
        }
    }

    fun clearCaches() {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isBusy = true, bannerMessage = null, errorMessage = null) }
            try {
                var reclaimed = 0L
                val downloadsDir = File(appContext.cacheDir, "downloads")
                if (downloadsDir.exists()) {
                    reclaimed += LinuxEnvironmentManager.computeDirectoryBytesSafe(downloadsDir)
                    downloadsDir.deleteRecursively()
                }
                val prootTmp = File(appContext.cacheDir, "proot-tmp")
                if (prootTmp.exists()) {
                    prootTmp.listFiles()?.forEach { child ->
                        if (child.isFile) {
                            reclaimed += child.length()
                            child.delete()
                        }
                    }
                }
                refreshStorage()
                val mb = reclaimed / (1024L * 1024L)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        bannerMessage = "Cleared temporary and download caches (~$mb MB reclaimed). Linux rootfs and projects preserved.",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(isBusy = false, errorMessage = "Cache cleanup failed: ${t.message}")
                }
            }
        }
    }

    /**
     * Builds a fully redacted diagnostic log export containing app/runtime metadata and service
     * logs with EVERY known provider key, MCP env secret, Git PAT, and OpenCode server password
     * scrubbed via [LogRedactor].
     */
    suspend fun buildRedactedLogExport(): String = withContext(Dispatchers.IO) {
        val persisted = prefsRepo.getSnapshot()
        val knownSecrets = mutableListOf<String>()

        if (persisted.serverPassword.isNotBlank()) {
            knownSecrets.add(persisted.serverPassword)
        }
        runCatching {
            db.providerDao().getAll().forEach { provider ->
                if (provider.encryptedApiKey.isNotBlank()) {
                    runCatching { secretStore.decrypt(provider.encryptedApiKey) }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?.let { knownSecrets.add(it) }
                }
            }
        }
        runCatching {
            db.mcpServerDao().getAll().forEach { server ->
                if (server.encryptedEnvJson.isNotBlank()) {
                    runCatching { McpEngine.decryptEnvMap(server.encryptedEnvJson, secretStore) }
                        .getOrNull()
                        ?.values
                        ?.filter { it.isNotBlank() }
                        ?.let { knownSecrets.addAll(it) }
                }
            }
        }
        runCatching {
            val gitPrefs = appContext.getSharedPreferences("infinity_git_secure_creds", Context.MODE_PRIVATE)
            val encPat = gitPrefs.getString("git_pat_encrypted", "").orEmpty()
            if (encPat.isNotBlank()) {
                runCatching { secretStore.decrypt(encPat) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { knownSecrets.add(it) }
            }
        }

        val header = buildString {
            appendLine("=== Infinity Code Redacted Diagnostics Export ===")
            appendLine("App Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Distro: ${persisted.linuxPrettyName.ifBlank { persisted.selectedDistro.displayName }} (${persisted.linuxArch.ifBlank { "aarch64" }})")
            appendLine("OpenCode: ${persisted.openCodeVersion.ifBlank { "Not installed" }}")
            appendLine("Notice: All API keys, PATs, Bearer/Basic auth headers, MCP env secrets, and loopback passwords are redacted.")
            appendLine()
        }
        val body = EnvironmentCoordinator.exportRedactedLogs(knownSecrets)
        LogRedactor.redact(header + body.ifBlank { "(No runtime logs captured yet.)" }, knownSecrets)
    }

    fun clearAppDataPreservingLinux() {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isBusy = true, bannerMessage = null, errorMessage = null) }
            try {
                val persisted = prefsRepo.getSnapshot()
                val existingProviders = db.providerDao().getAll()
                val health = EnvironmentCoordinator.sessionState.value.runtimeHealth

                // Revoke synced provider credentials from live OpenCode server if running
                if (health.isServerAlive && persisted.serverPassword.isNotBlank()) {
                    existingProviders.forEach { provider ->
                        runCatching {
                            openCodeClient.revokeProviderCredential(
                                openCodeProviderId = provider.openCodeProviderId,
                                port = health.port,
                                password = persisted.serverPassword,
                            )
                        }
                    }
                }

                // Clear provider entries from opencode.json and remove cached OpenCode auth.json inside rootfs
                val rootfs = prootRunner.rootfsDir(persisted.selectedDistro)
                if (rootfs.exists()) {
                    runCatching { openCodeClient.writeOpenCodeConfig(rootfs, emptyList()) }
                    runCatching { openCodeClient.clearManagedCustomAgents(rootfs) }
                    runCatching { File(rootfs, "root/.local/share/opencode/auth.json").delete() }
                }

                existingProviders.forEach { db.providerDao().deleteById(it.id) }
                db.modelCatalogDao().clearAllModels()
                db.modelCatalogDao().clearAllProjectOverrides()
                db.mcpServerDao().deleteAll()
                db.pluginDao().deleteAll()
                db.announcementDao().clearAll()
                // Delete all chat sessions safely inside a Room transaction
                db.runInTransaction {
                    val sqlite = db.openHelper.writableDatabase
                    sqlite.execSQL("DELETE FROM chat_search_fts")
                    sqlite.execSQL("DELETE FROM chat_messages")
                    sqlite.execSQL("DELETE FROM chat_sessions")
                }
                appContext.getSharedPreferences("infinity_git_secure_creds", Context.MODE_PRIVATE)
                    .edit().clear().apply()
                prefsRepo.clearUserAppPreferencesPreservingInstall()
                LogRedactor.clearRuntimeSecrets()
                if (persisted.serverPassword.isNotBlank()) {
                    LogRedactor.registerRuntimeSecret(persisted.serverPassword)
                }
                EnvironmentCoordinator.clearLogs()
                refreshStorage()
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        bannerMessage = "Cleared app chats, providers, OpenCode credentials, MCP configs, plugins, and Git tokens. Linux environment and workspace files were kept.",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(isBusy = false, errorMessage = "Clear app data failed: ${t.message}")
                }
            }
        }
    }
}
