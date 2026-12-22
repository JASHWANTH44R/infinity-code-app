package com.infinitycode.viewmodel

import android.os.Build
import com.infinitycode.data.ActiveModelTarget
import com.infinitycode.data.ChatRepository
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.ModelCatalogRepository.Companion.toCatalogModel
import com.infinitycode.data.ProviderRepository
import com.infinitycode.engine.ModelValidationResult
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.ProotRunner
import com.infinitycode.included.IncludedModels
import com.infinitycode.included.IncludedModelsManager
import com.infinitycode.included.OpenCodeFreeModels
import com.infinitycode.included.OpenCodeFreeModelsManager
import com.infinitycode.model.DeviceArch
import com.infinitycode.model.ReasoningVariantLabels
import com.infinitycode.service.EnvironmentCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Coordinates OpenCode model catalog refreshes, first-run free model auto-selection,
 * per-chat/per-project/global model overrides, and model validation.
 */
internal class ChatModelCatalogDelegate(
    private val chatRepo: ChatRepository,
    private val providerRepo: ProviderRepository,
    private val prefsRepo: InstallPreferencesRepository,
    private val openCodeClient: OpenCodeClient,
    private val modelCatalogRepo: ModelCatalogRepository,
    private val prootRunner: ProotRunner,
    private val chatUiState: MutableStateFlow<ChatScreenUiState>,
    private val providerUiState: MutableStateFlow<ProviderUiState>,
    private val modelCatalogUiState: MutableStateFlow<ModelCatalogUiState>,
    private val refreshConnectivity: () -> Unit,
    private val syncProviderToOpenCode: suspend (com.infinitycode.data.db.ProviderConfigEntity, String) -> Result<Unit>,
) {

    fun recomputeActiveModelBadge() {
        val chat = chatUiState.value
        val catState = modelCatalogUiState.value
        val providers = providerUiState.value.providers
        val projOverride = catState.activeProjectId?.let { pid ->
            catState.projectOverrides.firstOrNull { it.projectId == pid }
        }
        val resolved = ModelCatalogRepository.resolveEffectiveModelTarget(
            chatCatalogProviderId = chat.selectedCatalogProviderId,
            chatCatalogModelId = chat.selectedCatalogModelId,
            chatSavedProviderId = chat.selectedProviderId,
            projectOverride = projOverride,
            defaultCatalogProviderId = catState.defaultCatalogProviderId,
            defaultCatalogModelId = catState.defaultCatalogModelId,
            savedProviders = providers,
            catalogModels = catState.models,
            includedModels = catState.includedModels,
        )
        chatUiState.update { state ->
            val variants = resolved?.variants.orEmpty()
            val candidate = ReasoningVariantLabels.sanitize(
                state.selectedReasoningVariant ?: state.activeSession?.reasoningVariant,
            )
            val keptVariant = when {
                resolved == null -> candidate
                // While the catalog is (re)loading, variants can be momentarily empty. Do not
                // drop the user's choice or the chip; keep it until real variants arrive.
                variants.isEmpty() -> candidate
                else -> candidate?.let { v -> variants.firstOrNull { it.equals(v, ignoreCase = true) } }
            }
            val updatedUsage = state.sessionUsage.copy(
                contextWindowTokens = resolved?.contextWindow,
            )
            state.copy(
                activeModelDisplayLabel = resolved?.displayLabel,
                activeModelName = resolved?.modelDisplayName,
                activeModelIsFree = resolved?.isFree == true,
                activeModelContextWindow = resolved?.contextWindow,
                activeModelVariants = variants,
                activeModelSupportsReasoning = resolved?.supportsReasoning == true,
                selectedReasoningVariant = keptVariant,
                sessionUsage = updatedUsage,
            )
        }
    }

    /**
     * Provider ids connected through OpenCode's authenticated registry: integrations with a
     * connection plus credentials marked active. Used to make their models selectable without a
     * matching Room provider.
     */
    private suspend fun connectedOpenCodeProviderIds(): Set<String> = withContext(Dispatchers.IO) {
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) return@withContext emptySet()
        val password = runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")
        val ids = mutableSetOf<String>()
        openCodeClient.listIntegrations(port = health.port, password = password).getOrNull()?.forEach { integ ->
            if (integ.connected) ids += integ.id
        }
        openCodeClient.listCredentials(port = health.port, password = password).getOrNull()?.forEach { cred ->
            if (cred.active) ids += cred.integrationId
        }
        ids.filter { it.isNotBlank() }.toSet()
    }

    suspend fun resolveActiveModelTarget(
        activeProjectId: String?,
        chat: ChatScreenUiState = chatUiState.value,
    ): ActiveModelTarget? = withContext(Dispatchers.IO) {
            runCatching {
                val prefs = prefsRepo.getSnapshot()
                val providers = providerRepo.getAll()
                val cachedModels = IncludedModels.mergeCatalog(
                    OpenCodeFreeModels.applyAllowlist(
                        modelCatalogRepo.getCachedModels(),
                        OpenCodeFreeModelsManager.state.value.entries,
                    ),
                    IncludedModelsManager.state.value.models,
                )
                val projOverride = activeProjectId?.let { modelCatalogRepo.getProjectOverride(it) }
                val resolved = ModelCatalogRepository.resolveEffectiveModelTarget(
                    chatCatalogProviderId = chat.selectedCatalogProviderId,
                    chatCatalogModelId = chat.selectedCatalogModelId,
                    chatSavedProviderId = chat.selectedProviderId,
                    projectOverride = projOverride,
                    defaultCatalogProviderId = prefs.defaultCatalogProviderId,
                    defaultCatalogModelId = prefs.defaultCatalogModelId,
                    savedProviders = providers,
                    catalogModels = cachedModels,
                    includedModels = IncludedModelsManager.state.value.models,
                )
                if (
                    resolved != null &&
                    resolved.openCodeProviderId.equals("opencode", ignoreCase = true) &&
                    cachedModels.none {
                        it.providerId.equals("opencode", ignoreCase = true) &&
                            it.modelId.equals(resolved.modelId, ignoreCase = true)
                    }
                ) {
                    null
                } else {
                    resolved
                }
            }.getOrNull()
        }

    suspend fun refreshModelCatalog() = withContext(Dispatchers.IO) {
        runCatching { refreshConnectivity() }
        modelCatalogUiState.update { it.copy(connectedProviderIds = connectedOpenCodeProviderIds()) }
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        val directMode = !DeviceArch.fromSupportedAbis(Build.SUPPORTED_ABIS.toList()).isOpenCodeSupported
        val hadCached = modelCatalogUiState.value.models.isNotEmpty()
        modelCatalogUiState.update {
            it.copy(
                isRefreshing = true,
                isShowingCached = hadCached,
                catalogError = null,
                emptyReason = if (!hadCached) {
                    ModelCatalogRepository.emptyCatalogReason(
                        isOnline = chatUiState.value.isOnline,
                        lifecyclePhase = health.lifecyclePhase,
                        isServerAlive = health.isServerAlive,
                        lastCatalogError = null,
                        isRefreshing = true,
                        directChatMode = directMode,
                    )
                } else null,
            )
        }
        // 32-bit ARM phones have no local OpenCode server. Infinity Models and saved providers
        // are already merged into the picker; never surface OpenCode lifecycle errors here.
        if (directMode) {
            modelCatalogUiState.update {
                it.copy(
                    isRefreshing = false,
                    isShowingCached = false,
                    catalogError = null,
                    emptyReason = if (it.models.isEmpty()) {
                        "No models loaded yet. Use an Infinity Models model or connect an AI provider key in Providers."
                    } else null,
                )
            }
            recomputeActiveModelBadge()
            return@withContext
        }
        if (!health.isServerAlive) {
            val reason = ModelCatalogRepository.emptyCatalogReason(
                isOnline = chatUiState.value.isOnline,
                lifecyclePhase = health.lifecyclePhase,
                isServerAlive = false,
                lastCatalogError = health.lastError,
                isRefreshing = false,
            )
            modelCatalogUiState.update {
                it.copy(
                    isRefreshing = false,
                    catalogError = health.lastError,
                    emptyReason = if (it.models.isEmpty()) reason else null,
                )
            }
            return@withContext
        }

        try {
            val password = runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")
            val rootfs = runCatching { prootRunner.rootfsDir(prefsRepo.getSnapshot().selectedDistro) }.getOrNull()
            val savedProviders = providerRepo.getAll()
            val result = modelCatalogRepo.refreshFromOpenCode(
                port = health.port,
                password = password,
                rootfsDir = rootfs,
                savedProviders = savedProviders,
            )
            if (result.success) {
                val cachedNow = IncludedModels.mergeCatalog(
                    OpenCodeFreeModels.applyAllowlist(
                        modelCatalogRepo.getCachedModels(),
                        OpenCodeFreeModelsManager.state.value.entries,
                    ),
                    IncludedModelsManager.state.value.models,
                )
                val prefs = prefsRepo.getSnapshot()
                var noFreeNotice: String? = null

                // First-run default selection: ONLY ever select a usableNow model
                if (prefs.defaultCatalogModelId.isBlank()) {
                    val usablePick = ModelCatalogRepository.pickFirstRunFreeDefault(
                        cachedNow,
                        savedProviders,
                        IncludedModelsManager.currentDefaultModelId(),
                    )
                    if (usablePick != null) {
                        prefsRepo.setDefaultCatalogModel(usablePick.providerId, usablePick.modelId)
                        EnvironmentCoordinator.appendLog(
                            "MODELS",
                            "Auto-selected ready-to-use OpenCode default model: ${usablePick.providerId}/${usablePick.modelId}",
                        )
                    } else if (cachedNow.isNotEmpty()) {
                        noFreeNotice = "OpenCode returned ${cachedNow.size} model(s), but none are ready to use without setup. Connect a provider API key to start chatting."
                    }
                }

                val emptyMsg = if (cachedNow.isEmpty()) {
                    ModelCatalogRepository.emptyCatalogReason(
                        isOnline = chatUiState.value.isOnline,
                        lifecyclePhase = health.lifecyclePhase,
                        isServerAlive = true,
                        lastCatalogError = null,
                        isRefreshing = false,
                    )
                } else null

                val usableCount = cachedNow.count { ModelCatalogRepository.isUsableNow(it, savedProviders) }
                EnvironmentCoordinator.appendLog(
                    "MODELS",
                    "Loaded ${result.models.size} live models from OpenCode ${result.endpoint} ($usableCount ready to use, ${result.models.count { it.isFree }} free).",
                )
                modelCatalogUiState.update {
                    it.copy(
                        isRefreshing = false,
                        isShowingCached = false,
                        lastRefreshedAtMs = System.currentTimeMillis(),
                        catalogError = null,
                        emptyReason = emptyMsg,
                        firstRunNoFreeModelsNotice = noFreeNotice,
                    )
                }
                recomputeActiveModelBadge()
            } else {
                EnvironmentCoordinator.appendLog("MODELS", "Catalog refresh failed: ${result.error}", isError = true)
                val emptyMsg = if (modelCatalogUiState.value.models.isEmpty()) {
                    ModelCatalogRepository.emptyCatalogReason(
                        isOnline = chatUiState.value.isOnline,
                        lifecyclePhase = health.lifecyclePhase,
                        isServerAlive = health.isServerAlive,
                        lastCatalogError = result.error,
                        isRefreshing = false,
                    )
                } else null
                modelCatalogUiState.update {
                    it.copy(
                        isRefreshing = false,
                        catalogError = result.error,
                        emptyReason = emptyMsg,
                    )
                }
            }
        } catch (t: Throwable) {
            val errMsg = t.message ?: t.javaClass.simpleName
            EnvironmentCoordinator.appendLog("MODELS", "Catalog refresh error: $errMsg", isError = true)
            modelCatalogUiState.update {
                it.copy(
                    isRefreshing = false,
                    catalogError = errMsg,
                    emptyReason = if (it.models.isEmpty()) {
                        "Failed loading models from OpenCode: $errMsg"
                    } else null,
                )
            }
        }
    }

    suspend fun selectCatalogModelForActiveSession(providerId: String, modelId: String) =
        withContext(Dispatchers.IO) {
            runCatching {
                val matchingSaved = providerUiState.value.providers.firstOrNull {
                    it.openCodeProviderId.equals(providerId, ignoreCase = true)
                }
                // Always persist as default catalog model if none was set yet so fresh chats retain selection
                val currentPrefs = prefsRepo.getSnapshot()
                if (currentPrefs.defaultCatalogModelId.isBlank() || chatUiState.value.activeSession == null) {
                    prefsRepo.setDefaultCatalogModel(providerId, modelId)
                    val rootfs = prootRunner.rootfsDir(currentPrefs.selectedDistro)
                    if (rootfs.exists()) {
                        openCodeClient.writeOpenCodeConfig(
                            rootfsDir = rootfs,
                            providers = providerRepo.getAll(),
                            defaultModelOverride = "$providerId/$modelId",
                        )
                    }
                }
                val activeSession = chatUiState.value.activeSession ?: return@runCatching
                chatRepo.updateProviderAndModel(activeSession.localId, matchingSaved?.id ?: providerId, modelId)
                val remoteId = activeSession.openCodeSessionId
                val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
                if (!remoteId.isNullOrBlank() && health.isServerAlive) {
                    val password = runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")
                    if (matchingSaved != null) {
                        syncProviderToOpenCode(matchingSaved, password)
                    }
                    openCodeClient.switchSessionModel(
                        sessionId = remoteId,
                        openCodeProviderId = providerId,
                        modelId = modelId,
                        port = health.port,
                        password = password,
                    )
                }
            }.onFailure { t ->
                EnvironmentCoordinator.appendLog(
                    "MODELS",
                    "Model switch warning ($providerId/$modelId): ${t.message ?: t.javaClass.simpleName}",
                    isError = true,
                )
            }
        }

    suspend fun setGlobalDefaultModel(providerId: String, modelId: String) =
        withContext(Dispatchers.IO) {
            runCatching {
                prefsRepo.setDefaultCatalogModel(providerId, modelId)
                val rootfs = prootRunner.rootfsDir(prefsRepo.getSnapshot().selectedDistro)
                if (rootfs.exists()) {
                    openCodeClient.writeOpenCodeConfig(
                        rootfsDir = rootfs,
                        providers = providerRepo.getAll(),
                        defaultModelOverride = "$providerId/$modelId",
                        includedModels = IncludedModelsManager.currentEnabledModels(),
                    )
                }
            }.onFailure { t ->
                EnvironmentCoordinator.appendLog(
                    "MODELS",
                    "Failed updating global default model ($providerId/$modelId): ${t.message ?: t.javaClass.simpleName}",
                    isError = true,
                )
            }
            modelCatalogUiState.update {
                it.copy(
                    defaultCatalogProviderId = providerId,
                    defaultCatalogModelId = modelId,
                )
            }
            chatUiState.update {
                it.copy(
                    selectedCatalogProviderId = providerId,
                    selectedCatalogModelId = modelId,
                    errorMessage = null,
                )
            }
            recomputeActiveModelBadge()
        }

    suspend fun setProjectModelOverride(projectId: String, providerId: String, modelId: String, label: String) =
        withContext(Dispatchers.IO) {
            runCatching {
                modelCatalogRepo.setProjectOverride(projectId, providerId, modelId, label)
            }.onFailure { t ->
                EnvironmentCoordinator.appendLog(
                    "MODELS",
                    "Failed setting project model override: ${t.message ?: t.javaClass.simpleName}",
                    isError = true,
                )
            }
            recomputeActiveModelBadge()
        }

    suspend fun clearProjectModelOverride(projectId: String) =
        withContext(Dispatchers.IO) {
            runCatching {
                modelCatalogRepo.clearProjectOverride(projectId)
            }.onFailure { t ->
                EnvironmentCoordinator.appendLog(
                    "MODELS",
                    "Failed clearing project model override: ${t.message ?: t.javaClass.simpleName}",
                    isError = true,
                )
            }
            recomputeActiveModelBadge()
        }

    suspend fun validateAndSaveTypedModel(providerId: String, modelId: String, applyToProjectId: String?) =
        withContext(Dispatchers.IO) {
            modelCatalogUiState.update { it.copy(isValidating = true, validationResult = null) }
            val result = runCatching {
                val matchingSaved = providerUiState.value.providers.firstOrNull {
                    it.openCodeProviderId.equals(providerId, ignoreCase = true)
                }
                val apiKey = matchingSaved?.let { runCatching { providerRepo.decryptApiKey(it) }.getOrNull() }.orEmpty()
                val catalogModels = modelCatalogUiState.value.models.map { it.toCatalogModel() }
                openCodeClient.validateModel(
                    providerType = matchingSaved?.providerType,
                    openCodeProviderId = providerId,
                    modelId = modelId,
                    apiKey = apiKey,
                    baseUrl = matchingSaved?.baseUrl.orEmpty(),
                    catalogModels = catalogModels,
                )
            }.getOrElse { t ->
                ModelValidationResult.NetworkError("Validation failed: ${t.message ?: t.javaClass.simpleName}")
            }
            modelCatalogUiState.update { it.copy(isValidating = false, validationResult = result) }
            if (result is ModelValidationResult.Valid) {
                if (!applyToProjectId.isNullOrBlank()) {
                    setProjectModelOverride(
                        projectId = applyToProjectId,
                        providerId = providerId,
                        modelId = modelId,
                        label = result.catalogModel?.let { "${it.providerName} · ${it.modelName}" }
                            ?: "$providerId · $modelId",
                    )
                } else {
                    setGlobalDefaultModel(providerId, modelId)
                }
            }
        }
}
