package com.infinitycode.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.ProviderInput
import com.infinitycode.data.ProviderRepository
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.engine.OpenCodeAttachment
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.ProotRunner
import com.infinitycode.included.INCLUDED_PROVIDER_DISPLAY_NAME
import com.infinitycode.included.INCLUDED_PROVIDER_ID
import com.infinitycode.included.IncludedModels
import com.infinitycode.included.IncludedModelsManager
import com.infinitycode.model.DeviceArch
import com.infinitycode.model.LinuxDistro
import com.infinitycode.security.LogRedactor
import com.infinitycode.security.ProviderUrlValidator
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.LinuxEnvironmentService
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Handles provider configuration CRUD, OpenCode credential/config synchronization,
 * live config reload or clean restart, model catalog verification polling, backoff retries,
 * and bounded attachment reading on IO.
 */
internal class ChatProviderSyncDelegate(
    private val application: Application,
    private val providerRepo: ProviderRepository,
    private val prefsRepo: InstallPreferencesRepository,
    private val openCodeClient: OpenCodeClient,
    private val modelCatalogRepo: ModelCatalogRepository,
    private val prootRunner: ProotRunner,
    private val providerUiState: MutableStateFlow<ProviderUiState>,
    private val chatUiState: MutableStateFlow<ChatScreenUiState>,
    private val modelCatalogUiState: MutableStateFlow<ModelCatalogUiState>,
    private val recomputeActiveModelBadge: () -> Unit,
    private val refreshModelCatalog: () -> Unit,
) {
    @Volatile private var lastSyncedIncludedConfigSignature: String? = null
    @Volatile private var lastSyncedIncludedToken: String? = null

    suspend fun fetchProviderModels(input: ProviderInput) {
        providerUiState.update {
            it.copy(isFetchingModels = true, fetchedModels = emptyList(), errorMessage = null)
        }
        val key = if (input.apiKey.isNotBlank()) {
            input.apiKey.trim()
        } else {
            input.id?.let { id -> providerRepo.getById(id)?.let { providerRepo.decryptApiKey(it) } }.orEmpty()
        }
        openCodeClient.fetchProviderModels(input.type, input.baseUrl, key).fold(
            onSuccess = { models ->
                providerUiState.update {
                    it.copy(isFetchingModels = false, fetchedModels = models, errorMessage = null)
                }
            },
            onFailure = { error ->
                providerUiState.update {
                    it.copy(
                        isFetchingModels = false,
                        fetchedModels = emptyList(),
                        errorMessage = error.message ?: "Could not fetch models.",
                    )
                }
            },
        )
    }

    suspend fun testProviderConnection(input: ProviderInput) {
        providerUiState.update { it.copy(isTesting = true, testResult = null, errorMessage = null) }
        val keyToTest = if (input.apiKey.isNotBlank()) {
            input.apiKey.trim()
        } else {
            input.id?.let { id -> providerRepo.getById(id)?.let { providerRepo.decryptApiKey(it) } }.orEmpty()
        }
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        val password = prefsRepo.ensureServerPassword()
        val directOnly = !DeviceArch.fromSupportedAbis(Build.SUPPORTED_ABIS.toList()).isOpenCodeSupported
        val result = openCodeClient.testProviderConnection(
            type = input.type,
            apiKey = keyToTest,
            baseUrl = input.baseUrl,
            modelId = input.modelId,
            openCodePort = health.port,
            openCodePassword = password,
            includeOpenCodeStatus = !directOnly,
        )
        if (input.id != null) {
            providerRepo.recordTestResult(input.id, result.summary)
        }
        providerUiState.update { it.copy(isTesting = false, testResult = result) }
    }

    suspend fun saveProvider(input: ProviderInput, onSaved: () -> Unit) {
        providerUiState.update {
            it.copy(
                isSaving = true,
                errorMessage = null,
                statusBanner = "Applying provider…",
            )
        }
        val validationError = validateProviderInput(input)
        if (validationError != null) {
            providerUiState.update {
                it.copy(isSaving = false, statusBanner = null, errorMessage = validationError)
            }
            return
        }
        try {
            val saved = providerRepo.saveProvider(input)
            val password = prefsRepo.ensureServerPassword()
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth

            // Always write opencode.json cleanly on disk if rootfs exists
            val prefs = prefsRepo.getSnapshot()
            val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
            if (rootfs.exists()) {
                openCodeClient.writeOpenCodeConfig(rootfs, providerRepo.getAll()).getOrThrow()
            }

            chatUiState.update {
                it.copy(
                    selectedProviderId = saved.id,
                    selectedCatalogProviderId = null,
                    selectedCatalogModelId = null,
                    errorMessage = null,
                )
            }

            // 32-bit ARM devices use direct chat (no OpenCode agent). The provider is ready as
            // soon as it is saved locally, so skip OpenCode credential sync/pending messaging.
            if (!DeviceArch.fromSupportedAbis(Build.SUPPORTED_ABIS.toList()).isOpenCodeSupported) {
                providerRepo.markSynced(saved.id)
                EnvironmentCoordinator.appendLog("PROVIDERS", "Saved provider ${saved.name} (${saved.modelId}) for direct chat.")
                providerUiState.update {
                    it.copy(
                        isSaving = false,
                        statusBanner = "Saved ${saved.name} (${saved.modelId}) — ready for direct chat.",
                        errorMessage = null,
                    )
                }
                onSaved()
                return
            }

            if (!health.isServerAlive) {
                val pendingMsg = "OpenCode server is not running (${health.lifecyclePhase.label}). " +
                    "Provider saved securely and marked Sync Pending; it will sync automatically when OpenCode starts."
                providerRepo.markSyncPending(saved.id, pendingMsg)
                EnvironmentCoordinator.appendLog("OPENCODE", "Provider sync pending for ${saved.name}: $pendingMsg", isError = true)
                providerUiState.update {
                    it.copy(
                        isSaving = false,
                        statusBanner = "Saved ${saved.name} (${saved.modelId}) securely on device — sync pending.",
                        errorMessage = pendingMsg,
                    )
                }
                onSaved()
                return
            }

            // Server is alive: sync credential and reload/restart config if needed
            val syncResult = syncProviderToOpenCode(saved, password)
            if (syncResult.isFailure) {
                val redactedErr = LogRedactor.redact(
                    syncResult.exceptionOrNull()?.message ?: "Failed syncing provider with OpenCode.",
                    listOf(input.apiKey, password),
                )
                providerRepo.markSyncPending(saved.id, redactedErr)
                EnvironmentCoordinator.appendLog(
                    "OPENCODE",
                    "Provider sync failed for ${saved.name}: $redactedErr",
                    isError = true,
                )
                providerUiState.update {
                    it.copy(
                        isSaving = false,
                        statusBanner = "Saved ${saved.name} on device, but OpenCode sync failed (queued for retry).",
                        errorMessage = "OpenCode sync error: $redactedErr",
                    )
                }
                return
            }

            providerRepo.markSynced(saved.id)
            EnvironmentCoordinator.appendLog("OPENCODE", "Synced provider ${saved.name} (${saved.openCodeProviderId}) to OpenCode.")

            var reloadNote = ""
            if (requiresOpenCodeConfigReload(saved)) {
                providerUiState.update { it.copy(statusBanner = "Applying provider… reloading OpenCode config") }
                val reloadRes = openCodeClient.reloadConfig(port = health.port, password = password)
                EnvironmentCoordinator.appendLog("OPENCODE", reloadRes.detail)
                if (reloadRes.reloaded) {
                    reloadNote = " Config reloaded live."
                } else {
                    providerUiState.update { it.copy(statusBanner = "Applying provider… restarting OpenCode") }
                    val restartedOk = restartOpenCodeSafelyAndWait(prefs.selectedDistro)
                    reloadNote = if (restartedOk) {
                        " OpenCode restarted cleanly to apply opencode.json."
                    } else {
                        " Restart requested; waiting for OpenCode to become healthy."
                    }
                }
            }

            providerUiState.update { it.copy(statusBanner = "Applying provider… verifying models") }
            val (catalogOk, matchedCount, lastCatalogErr) = pollCatalogForProvider(
                openCodeProviderId = saved.openCodeProviderId,
                port = EnvironmentCoordinator.sessionState.value.runtimeHealth.port,
                password = password,
            )

            val finalBanner = when {
                catalogOk && matchedCount > 0 ->
                    "Saved ${saved.name} (${saved.modelId}).$reloadNote Verified $matchedCount model(s) in OpenCode."
                catalogOk ->
                    "Saved ${saved.name} (${saved.modelId}) and synced with OpenCode.$reloadNote"
                else ->
                    "Saved ${saved.name} (${saved.modelId}) and synced credential.$reloadNote"
            }
            val finalError = if (!catalogOk && !lastCatalogErr.isNullOrBlank()) {
                "Provider synced, but model catalog refresh failed: ${LogRedactor.redact(lastCatalogErr, listOf(password))}"
            } else {
                null
            }
            providerUiState.update {
                it.copy(
                    isSaving = false,
                    statusBanner = finalBanner,
                    errorMessage = finalError,
                )
            }
            onSaved()
        } catch (t: Throwable) {
            val redacted = LogRedactor.redact(
                t.message ?: "Could not save provider configuration.",
                listOf(input.apiKey),
            )
            EnvironmentCoordinator.appendLog("OPENCODE", "Save provider failed: $redacted", isError = true)
            providerUiState.update {
                it.copy(
                    isSaving = false,
                    statusBanner = null,
                    errorMessage = redacted,
                )
            }
        }
    }

    suspend fun retrySyncProvider(providerId: String) {
        val provider = providerRepo.getById(providerId) ?: return
        providerUiState.update {
            it.copy(isSaving = true, statusBanner = "Applying provider ${provider.name}…", errorMessage = null)
        }
        val password = prefsRepo.ensureServerPassword()
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) {
            val msg = "OpenCode server is not running (${health.lifecyclePhase.label}). Start OpenCode first."
            providerRepo.markSyncPending(provider.id, msg)
            EnvironmentCoordinator.appendLog("OPENCODE", "Retry sync deferred for ${provider.name}: $msg", isError = true)
            providerUiState.update { it.copy(isSaving = false, statusBanner = null, errorMessage = msg) }
            return
        }
        val res = syncProviderToOpenCode(provider, password)
        if (res.isSuccess) {
            providerRepo.markSynced(provider.id)
            if (requiresOpenCodeConfigReload(provider)) {
                val reloadRes = openCodeClient.reloadConfig(port = health.port, password = password)
                EnvironmentCoordinator.appendLog("OPENCODE", reloadRes.detail)
                if (!reloadRes.reloaded) {
                    restartOpenCodeSafelyAndWait(prefsRepo.getSnapshot().selectedDistro)
                }
            }
            val (ok, count, err) = pollCatalogForProvider(provider.openCodeProviderId, health.port, password)
            providerUiState.update {
                it.copy(
                    isSaving = false,
                    statusBanner = if (ok) "Synced ${provider.name} ($count model(s) visible)." else "Synced ${provider.name}.",
                    errorMessage = if (!ok) err else null,
                )
            }
        } else {
            val redacted = LogRedactor.redact(
                res.exceptionOrNull()?.message ?: "Provider sync failed.",
                listOf(password),
            )
            providerRepo.markSyncPending(provider.id, redacted)
            EnvironmentCoordinator.appendLog("OPENCODE", "Retry sync failed for ${provider.name}: $redacted", isError = true)
            providerUiState.update {
                it.copy(isSaving = false, statusBanner = null, errorMessage = "OpenCode sync error: $redacted")
            }
        }
    }

    suspend fun syncPendingProvidersWithBackoff() {
        val pending = providerRepo.getPendingSyncProviders()
        if (pending.isEmpty()) return
        val password = prefsRepo.ensureServerPassword()
        var needsConfigReload = false
        EnvironmentCoordinator.appendLog(
            "OPENCODE",
            "Auto-syncing ${pending.size} pending provider(s) after OpenCode became healthy…",
        )
        for (provider in pending) {
            val outcome = ProviderRepository.runSyncWithBackoff { attempt ->
                EnvironmentCoordinator.appendLog("OPENCODE", "Syncing pending provider '${provider.name}' (attempt $attempt)…")
                syncProviderToOpenCode(provider, password)
            }
            if (outcome.succeeded) {
                providerRepo.markSynced(provider.id)
                if (requiresOpenCodeConfigReload(provider)) {
                    needsConfigReload = true
                }
                EnvironmentCoordinator.appendLog(
                    "OPENCODE",
                    "Pending provider '${provider.name}' synced cleanly on attempt ${outcome.attemptsUsed}.",
                )
            } else {
                val err = outcome.lastError ?: "Provider sync failed after ${outcome.attemptsUsed} attempts."
                providerRepo.markSyncPending(provider.id, err)
                EnvironmentCoordinator.appendLog(
                    "OPENCODE",
                    "Pending provider '${provider.name}' still failed after ${outcome.attemptsUsed} attempts: $err",
                    isError = true,
                )
            }
        }
        if (needsConfigReload && EnvironmentCoordinator.sessionState.value.runtimeHealth.isServerAlive) {
            val port = EnvironmentCoordinator.sessionState.value.runtimeHealth.port
            val reloadRes = openCodeClient.reloadConfig(port = port, password = password)
            EnvironmentCoordinator.appendLog("OPENCODE", reloadRes.detail)
            if (!reloadRes.reloaded) {
                restartOpenCodeSafelyAndWait(prefsRepo.getSnapshot().selectedDistro)
            }
        }
    }

    suspend fun setDefaultProvider(providerId: String) {
        providerRepo.setDefault(providerId)
        val provider = providerRepo.getById(providerId) ?: return
        prefsRepo.setDefaultCatalogModel(provider.openCodeProviderId, provider.modelId)
        chatUiState.update {
            it.copy(
                selectedProviderId = provider.id,
                selectedCatalogProviderId = null,
                selectedCatalogModelId = null,
            )
        }
        val password = prefsRepo.ensureServerPassword()
        val syncRes = syncProviderToOpenCode(provider, password)
        if (syncRes.isSuccess) {
            providerRepo.markSynced(provider.id)
        } else {
            val err = LogRedactor.redact(syncRes.exceptionOrNull()?.message ?: "Sync failed", listOf(password))
            providerRepo.markSyncPending(provider.id, err)
            EnvironmentCoordinator.appendLog("OPENCODE", "Default provider sync failed for ${provider.name}: $err", isError = true)
        }
        refreshModelCatalog()
    }

    suspend fun deleteProvider(providerId: String) {
        val existing = providerRepo.getById(providerId)
        providerRepo.deleteProvider(providerId)
        val all = providerRepo.getAll()
        val prefs = prefsRepo.getSnapshot()
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (existing != null && health.isServerAlive) {
            val password = prefsRepo.ensureServerPassword()
            openCodeClient.revokeProviderCredential(
                openCodeProviderId = existing.openCodeProviderId,
                port = health.port,
                password = password,
            )
        }
        val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
        if (rootfs.exists()) {
            openCodeClient.writeOpenCodeConfig(rootfs, all)
        }
        if (existing != null) {
            if (prefs.defaultCatalogProviderId.equals(existing.openCodeProviderId, ignoreCase = true) ||
                prefs.defaultCatalogProviderId.equals(existing.providerTypeId, ignoreCase = true)
            ) {
                prefsRepo.setDefaultCatalogModel("", "")
                modelCatalogUiState.update {
                    it.copy(defaultCatalogProviderId = "", defaultCatalogModelId = "")
                }
            }
            chatUiState.update { state ->
                val clearSaved = state.selectedProviderId == existing.id
                val clearCatalog = state.selectedCatalogProviderId.equals(existing.openCodeProviderId, ignoreCase = true) ||
                    state.selectedCatalogProviderId.equals(existing.providerTypeId, ignoreCase = true)
                state.copy(
                    selectedProviderId = if (clearSaved) null else state.selectedProviderId,
                    selectedCatalogProviderId = if (clearCatalog) null else state.selectedCatalogProviderId,
                    selectedCatalogModelId = if (clearCatalog) null else state.selectedCatalogModelId,
                )
            }
        }
        providerUiState.update {
            it.copy(statusBanner = "Revoked and removed ${existing?.name ?: "provider"}.")
        }
        recomputeActiveModelBadge()
        refreshModelCatalog()
    }

    suspend fun syncProviderToOpenCode(
        provider: ProviderConfigEntity,
        serverPassword: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = prefsRepo.getSnapshot()
            val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
            val allProviders = providerRepo.getAll()
            if (rootfs.exists()) {
                openCodeClient.writeOpenCodeConfig(rootfs, allProviders).getOrThrow()
            }
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!health.isServerAlive) {
                throw IOException("OpenCode server is not running (${health.lifecyclePhase.label}).")
            }
            val plainKey = providerRepo.decryptApiKey(provider)
            if (plainKey.isNotBlank()) {
                openCodeClient.syncProviderCredential(
                    openCodeProviderId = provider.openCodeProviderId,
                    label = provider.name,
                    apiKey = plainKey,
                    port = health.port,
                    password = serverPassword,
                ).getOrThrow()
            }
        }
    }

    /**
     * Writes the hidden included-models provider into opencode.json, syncs the current
     * Supabase session token into OpenCode's credential store, and reloads/restarts OpenCode
     * only when the enabled model list actually changed. Real provider keys never enter this path.
     */
    suspend fun syncIncludedProviderToOpenCode() = withContext(Dispatchers.IO) {
        if (!IncludedModels.isConfigured()) return@withContext
        val models = IncludedModelsManager.currentEnabledModels()
        val baseUrl = IncludedModels.chatProxyBaseUrl()
        val signature = "$baseUrl|" + models.joinToString(",") { "${it.id}:${it.displayName}" }
        val prefs = prefsRepo.getSnapshot()
        val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
        val configFile = java.io.File(rootfs, "root/.config/opencode/opencode.json")
        var wroteConfig = false
        var configChanged = false
        if (rootfs.exists()) {
            val beforeText = if (configFile.exists()) {
                runCatching { configFile.readText() }.getOrNull()
            } else null
            val write = openCodeClient.writeOpenCodeConfig(
                rootfsDir = rootfs,
                providers = providerRepo.getAll(),
                includedModels = models,
            )
            if (write.isFailure) {
                val err = LogRedactor.redact(
                    write.exceptionOrNull()?.message ?: "write failed",
                    listOf(prefs.serverPassword),
                )
                EnvironmentCoordinator.appendLog(
                    "MODELS",
                    "Included provider config write failed: $err",
                    isError = true,
                )
                return@withContext
            }
            val afterText = runCatching { configFile.readText() }.getOrNull()
            wroteConfig = true
            configChanged = beforeText != afterText
        }
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) {
            if (wroteConfig) lastSyncedIncludedConfigSignature = signature
            return@withContext
        }
        val password = runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")
        val token = IncludedModelsManager.session.value?.accessToken
            ?: runCatching { IncludedModelsManager.ensureFreshAccessToken() }.getOrNull()
        if (!token.isNullOrBlank() && token != lastSyncedIncludedToken) {
            val credRes = openCodeClient.syncProviderCredential(
                openCodeProviderId = INCLUDED_PROVIDER_ID,
                label = INCLUDED_PROVIDER_DISPLAY_NAME,
                apiKey = token,
                port = health.port,
                password = password,
            )
            if (credRes.isSuccess) {
                lastSyncedIncludedToken = token
            } else {
                val err = LogRedactor.redact(
                    credRes.exceptionOrNull()?.message ?: "credential sync failed",
                    listOf(token, password),
                )
                EnvironmentCoordinator.appendLog(
                    "MODELS",
                    "Included provider credential sync failed: $err",
                    isError = true,
                )
            }
        }
        val changed = lastSyncedIncludedConfigSignature != signature
        if (changed) {
            var applied = true
            val reload = openCodeClient.reloadConfig(port = health.port, password = password)
            if (reload.reloaded) {
                EnvironmentCoordinator.appendLog(
                    "MODELS",
                    "Included models updated live (${models.size} enabled).",
                )
            } else if (wroteConfig && !configChanged) {
                // Fresh app process with the exact same opencode.json already on disk: the
                // server was started with this config, so do not burn a 20s restart inside a
                // chat turn just because the in-memory signature started out null.
                EnvironmentCoordinator.appendLog(
                    "MODELS",
                    "Included provider config already current; skipping OpenCode restart.",
                )
            } else {
                val restarted = restartOpenCodeSafelyAndWait(prefs.selectedDistro)
                applied = restarted
                EnvironmentCoordinator.appendLog(
                    "MODELS",
                    if (restarted) "OpenCode restarted to apply included model changes."
                    else "OpenCode restart requested for included model changes.",
                    isError = !restarted,
                )
            }
            if (applied) {
                lastSyncedIncludedConfigSignature = signature
            }
        }
    }

    /** Ensures the hidden provider's bearer token matches the latest session before a chat turn. */
    suspend fun ensureIncludedCredentialFresh() {
        if (!IncludedModels.isConfigured()) return
        val token = IncludedModelsManager.ensureFreshAccessToken() ?: return
        if (token == lastSyncedIncludedToken) return
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) return
        val prefs = prefsRepo.getSnapshot()
        val password = runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")
        val credRes = openCodeClient.syncProviderCredential(
            openCodeProviderId = INCLUDED_PROVIDER_ID,
            label = INCLUDED_PROVIDER_DISPLAY_NAME,
            apiKey = token,
            port = health.port,
            password = password,
        )
        if (credRes.isSuccess) {
            lastSyncedIncludedToken = token
        } else {
            val err = LogRedactor.redact(
                credRes.exceptionOrNull()?.message ?: "credential sync failed",
                listOf(token, password),
            )
            EnvironmentCoordinator.appendLog(
                "MODELS",
                "Included provider credential refresh failed: $err",
                isError = true,
            )
        }
    }

    suspend fun readAttachmentsSafely(
        items: List<ComposerAttachment>,
        maxImageBytes: Int = 2_500_000,
    ): List<OpenCodeAttachment> =
        withContext(Dispatchers.IO) {
            val maxNonImageBytes = 4 * 1024 * 1024
            val maxRawImageReadBytes = 16 * 1024 * 1024
            items.mapNotNull { item ->
                runCatching {
                    val uri = Uri.parse(item.uriString)
                    val resolvedMime = (application.contentResolver.getType(uri) ?: item.mimeType)
                        .trim()
                        .ifBlank { "application/octet-stream" }
                    val isImage = resolvedMime.startsWith("image/", ignoreCase = true)
                    val readCap = if (isImage) maxRawImageReadBytes else maxNonImageBytes
                    var truncated = false
                    val raw = application.contentResolver.openInputStream(uri)?.use { stream ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = stream.read(buf)
                            if (n < 0) break
                            val remaining = readCap - total
                            if (remaining <= 0) {
                                truncated = true
                                break
                            }
                            val toWrite = minOf(n, remaining)
                            out.write(buf, 0, toWrite)
                            total += toWrite
                            if (n > remaining) {
                                truncated = true
                                break
                            }
                        }
                        out.toByteArray()
                    } ?: return@mapNotNull null

                    val (finalBytes, finalMime) = if (isImage && (truncated || raw.size > maxImageBytes)) {
                        if (truncated) return@mapNotNull null
                        shrinkImageBytesIfNeeded(raw, maxImageBytes)?.let { it to "image/jpeg" }
                            ?: return@mapNotNull null
                    } else {
                        raw to resolvedMime
                    }

                    OpenCodeAttachment(
                        name = item.name,
                        mimeType = finalMime,
                        bytes = finalBytes,
                    )
                }.getOrNull()
            }
        }

    private fun shrinkImageBytesIfNeeded(raw: ByteArray, targetMaxBytes: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val maxDim = 1600
        var sample = 1
        while ((bounds.outWidth / sample) > maxDim * 2 || (bounds.outHeight / sample) > maxDim * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, decodeOpts) ?: return null
        val scale = minOf(
            maxDim.toFloat() / decoded.width.coerceAtLeast(1),
            maxDim.toFloat() / decoded.height.coerceAtLeast(1),
            1f,
        )
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true,
            ).also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }
        return try {
            var quality = 84
            var result = ByteArray(0)
            while (quality >= 40) {
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                result = baos.toByteArray()
                if (result.size <= targetMaxBytes) break
                quality -= 12
            }
            result.takeIf { it.isNotEmpty() }
        } finally {
            scaled.recycle()
        }
    }

    private fun requiresOpenCodeConfigReload(provider: ProviderConfigEntity): Boolean {
        val isCustomOrLocal = provider.providerType == ProviderType.CUSTOM_OPENAI_COMPATIBLE ||
            provider.providerType == ProviderType.OLLAMA_LOCAL
        val hasCustomBase = provider.baseUrl.isNotBlank() &&
            !provider.baseUrl.trimEnd('/').equals(provider.providerType.defaultBaseUrl.trimEnd('/'), ignoreCase = true)
        return isCustomOrLocal || hasCustomBase
    }

    private suspend fun restartOpenCodeSafelyAndWait(distro: LinuxDistro): Boolean {
        LinuxEnvironmentService.sendAction(
            application,
            LinuxEnvironmentService.ACTION_RESTART_SERVER,
            distro,
        )
        delay(800L)
        var waited = 0L
        while (waited < 20_000L) {
            val h = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (h.isServerAlive && h.activeMaintenanceTask == null) {
                return true
            }
            delay(500L)
            waited += 500L
        }
        return EnvironmentCoordinator.sessionState.value.runtimeHealth.isServerAlive
    }

    private suspend fun pollCatalogForProvider(
        openCodeProviderId: String,
        port: Int,
        password: String,
        maxAttempts: Int = 5,
        intervalMs: Long = 1_000L,
    ): Triple<Boolean, Int, String?> {
        var lastError: String? = null
        var anySuccess = false
        for (attempt in 1..maxAttempts) {
            val res = modelCatalogRepo.refreshFromOpenCode(port = port, password = password)
            if (res.success) {
                anySuccess = true
                val matched = res.models.count { it.providerId.equals(openCodeProviderId, ignoreCase = true) }
                modelCatalogUiState.update {
                    it.copy(
                        isRefreshing = false,
                        isShowingCached = false,
                        lastRefreshedAtMs = System.currentTimeMillis(),
                        catalogError = null,
                        emptyReason = null,
                    )
                }
                recomputeActiveModelBadge()
                if (matched > 0) {
                    return Triple(true, matched, null)
                }
            } else {
                lastError = res.error
            }
            if (attempt < maxAttempts) {
                delay(intervalMs)
            }
        }
        if (!anySuccess && !lastError.isNullOrBlank()) {
            modelCatalogUiState.update { it.copy(isRefreshing = false, catalogError = lastError) }
        }
        return Triple(anySuccess, 0, lastError)
    }

    private fun validateProviderInput(input: ProviderInput): String? {
        if (input.modelId.trim().isEmpty()) {
            return "Model ID is required (for example: ${input.type.defaultModelId.ifBlank { "gpt-4.1" }})."
        }
        val effectiveUrl = input.baseUrl.trim().ifBlank { input.type.defaultBaseUrl }
        if (input.type.requiresBaseUrl || input.type == ProviderType.OLLAMA_LOCAL || input.baseUrl.isNotBlank()) {
            val urlCheck = ProviderUrlValidator.validateBaseUrl(effectiveUrl)
            if (!urlCheck.isValid) {
                return urlCheck.errorMessage
            }
        }
        if (input.id == null && input.apiKey.trim().isEmpty() && input.type.requiresApiKey) {
            return "Enter your ${input.type.displayName} API key."
        }
        return null
    }
}
