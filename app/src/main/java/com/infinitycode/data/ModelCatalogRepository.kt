package com.infinitycode.data

import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ModelCatalogDao
import com.infinitycode.data.db.ProjectModelOverrideEntity
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.engine.OpenCodeCatalogModel
import com.infinitycode.engine.OpenCodeCatalogResult
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.included.INCLUDED_PROVIDER_DISPLAY_NAME
import com.infinitycode.included.IncludedModel
import com.infinitycode.included.IncludedModels
import com.infinitycode.model.OpenCodeLifecyclePhase
import java.io.File
import kotlinx.coroutines.flow.Flow

data class ActiveModelTarget(
    val openCodeProviderId: String,
    val modelId: String,
    /** Provider-qualified label (e.g. "OpenCode · big-pickle") for status/details surfaces. */
    val displayLabel: String,
    /** Actual selected model name (displayName) without any group/provider prefix. */
    val modelDisplayName: String = displayLabel,
    val isFree: Boolean,
    val usableNow: Boolean = true,
    val savedProvider: ProviderConfigEntity? = null,
    val source: String = "default",
    val contextWindow: Long? = null,
    val variants: List<String> = emptyList(),
    val supportsReasoning: Boolean = false,
)

/**
 * Manages OpenCode's live provider/model catalog, Room cache (`cached_catalog_models`),
 * first-run free model auto-selection, and per-project model overrides (`project_model_overrides`).
 *
 * Guarantees:
 * - Never fabricates model lists, prices, context windows, or Free/Paid tags.
 * - Keeps the last good catalog cached in Room so the picker remains usable while refreshing.
 */
class ModelCatalogRepository(
    private val dao: ModelCatalogDao,
    private val openCodeClient: OpenCodeClient = OpenCodeClient(),
) {

    val catalogModelsFlow: Flow<List<CachedCatalogModelEntity>> = dao.observeAllModels()
    val projectOverridesFlow: Flow<List<ProjectModelOverrideEntity>> = dao.observeAllProjectOverrides()

    suspend fun getCachedModels(): List<CachedCatalogModelEntity> = dao.getAllModels()

    suspend fun getProjectOverride(projectId: String): ProjectModelOverrideEntity? =
        dao.getProjectOverride(projectId)

    suspend fun setProjectOverride(
        projectId: String,
        providerId: String,
        modelId: String,
        displayLabel: String = "",
    ) {
        dao.upsertProjectOverride(
            ProjectModelOverrideEntity(
                projectId = projectId,
                openCodeProviderId = providerId,
                modelId = modelId,
                savedProviderConfigId = displayLabel.ifBlank { null },
                updatedAtMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun clearProjectOverride(projectId: String) {
        dao.deleteProjectOverride(projectId)
    }

    suspend fun clearCache() {
        dao.clearAllModels()
    }

    suspend fun updateProviderUsability(providerId: String, connected: Boolean) {
        val usable = connected || isOpenCodeBuiltInProvider(providerId)
        dao.updateProviderUsability(providerId = providerId, connected = connected, usableNow = usable)
    }

    suspend fun refreshFromOpenCode(
        port: Int = OpenCodeClient.DEFAULT_PORT,
        username: String = OpenCodeClient.DEFAULT_USERNAME,
        password: String = "",
        rootfsDir: File? = null,
        savedProviders: List<ProviderConfigEntity> = emptyList(),
    ): OpenCodeCatalogResult {
        var result = openCodeClient.fetchModelCatalog(
            port = port,
            username = username,
            password = password,
        )
        if (!result.success && result.diagnostics.any { it.httpCode == 200 }) {
            val fallback = openCodeClient.fetchFallbackModelCatalog(rootfsDir = rootfsDir)
            if (fallback.success && fallback.models.isNotEmpty()) {
                result = fallback
            }
        }
        if (result.success) {
            val now = System.currentTimeMillis()
            // Some catalog sources (notably the models.dev fallback) do not expose OpenCode's
            // reasoning "variants". Keep the variants we already know for a model instead of
            // wiping them, so the Thinking selector does not randomly disappear after a refresh.
            val previousVariants = runCatching {
                dao.getAllModels().associate { it.compositeId to it.variantsCsv }
            }.getOrDefault(emptyMap())
            // Cache every model the server reports. What the user may see or pick is decided later
            // by `visibleModelsForUser` (free models, saved provider keys, and providers connected
            // through OpenCode's authenticated registry), so registry-connected models stay
            // selectable without a local Room provider row.
            val entities = result.models
                .map { it.toEntity(now) }
                .map { entity ->
                    if (entity.variantsCsv.isBlank()) {
                        val kept = previousVariants[entity.compositeId]
                        if (!kept.isNullOrBlank()) entity.copy(variantsCsv = kept) else entity
                    } else {
                        entity
                    }
                }
            if (entities.isNotEmpty()) {
                dao.replaceCatalog(entities)
            }
        }
        return result
    }

    companion object {
        fun isOpenCodeBuiltInProvider(providerId: String): Boolean =
            providerId.trim().equals("opencode", ignoreCase = true)

        fun isOpenCodeFreeModel(model: CachedCatalogModelEntity): Boolean =
            isOpenCodeBuiltInProvider(model.providerId) && model.isFree

        fun hasSavedProviderKey(
            providerId: String,
            savedProviders: List<ProviderConfigEntity>,
            providerName: String = "",
        ): Boolean {
            val normalizedId = providerId.trim()
            val normalizedName = providerName.trim()
            if (normalizedId.isEmpty() && normalizedName.isEmpty()) return false
            return savedProviders.any { saved ->
                val savedOcId = saved.openCodeProviderId.trim()
                val savedOcSlug = savedOcId.removePrefix("custom-")
                val savedTypeId = saved.providerTypeId.trim()
                val savedName = saved.name.trim()
                val matchesProvider =
                    (normalizedId.isNotEmpty() && (
                        savedOcId.equals(normalizedId, ignoreCase = true) ||
                            savedOcSlug.equals(normalizedId, ignoreCase = true) ||
                            savedTypeId.equals(normalizedId, ignoreCase = true) ||
                            savedName.equals(normalizedId, ignoreCase = true)
                        )) ||
                        (normalizedName.isNotEmpty() && savedName.equals(normalizedName, ignoreCase = true))
                matchesProvider && (saved.encryptedApiKey.isNotBlank() || !saved.providerType.requiresApiKey)
            }
        }

        /**
         * Returns true ONLY when:
         * - The model is an OpenCode built-in FREE model (`providerId == "opencode"` and `isFree == true`), OR
         * - The user has explicitly entered and saved credentials for that provider in [savedProviders].
         *
         * All other providers (including third-party zero-cost models like Agnes AI / AIHubMix and
         * paid OpenCode models) remain hidden and unusable until the user enters an API key for
         * that provider.
         */
        fun isUsableNow(
            model: CachedCatalogModelEntity,
            savedProviders: List<ProviderConfigEntity> = emptyList(),
            connectedOpenCodeProviderIds: Set<String> = emptySet(),
        ): Boolean =
            isOpenCodeFreeModel(model) ||
                IncludedModels.isIncludedProvider(model.providerId) ||
                hasSavedProviderKey(model.providerId, savedProviders, model.providerName) ||
                connectedOpenCodeProviderIds.any { it.equals(model.providerId, ignoreCase = true) }

        /**
         * Filters catalog models strictly to those the user is allowed to see and select right now:
         * OpenCode free models, models belonging to providers with a saved key, and models of
         * providers connected through OpenCode itself (the authenticated provider registry).
         */
        fun visibleModelsForUser(
            models: List<CachedCatalogModelEntity>,
            savedProviders: List<ProviderConfigEntity>,
            connectedOpenCodeProviderIds: Set<String> = emptySet(),
        ): List<CachedCatalogModelEntity> =
            models.filter { isUsableNow(it, savedProviders, connectedOpenCodeProviderIds) }

        fun OpenCodeCatalogModel.toEntity(fetchedAtMs: Long = System.currentTimeMillis()): CachedCatalogModelEntity {
            val computedUsableNow = isConnected || (isOpenCodeBuiltInProvider(providerId) && isFree)
            return CachedCatalogModelEntity(
                compositeId = compositeKey,
                providerId = providerId,
                providerName = providerName,
                modelId = modelId,
                modelName = modelName,
                isFree = isFree,
                isConnected = isConnected,
                usableNow = computedUsableNow,
                requiresApiKey = !(isOpenCodeBuiltInProvider(providerId) && isFree),
                contextWindow = contextWindow?.toLong(),
                maxOutputTokens = maxOutputTokens?.toLong(),
                costInputPerMillion = costInputPerMillion,
                costOutputPerMillion = costOutputPerMillion,
                supportsReasoning = supportsReasoning,
                supportsTools = supportsTools,
                supportsVision = supportsVision,
                status = status,
                variantsCsv = variants.joinToString(","),
                fetchedAtMs = fetchedAtMs,
            )
        }

        fun CachedCatalogModelEntity.toCatalogModel(): OpenCodeCatalogModel =
            OpenCodeCatalogModel(
                providerId = providerId,
                providerName = providerName,
                modelId = modelId,
                modelName = modelName,
                isFree = isFree,
                isConnected = isConnected,
                usableNow = isConnected || (isOpenCodeBuiltInProvider(providerId) && isFree),
                isDefaultForProvider = false,
                contextWindow = contextWindow?.toInt(),
                maxOutputTokens = maxOutputTokens?.toInt(),
                costInputPerMillion = costInputPerMillion,
                costOutputPerMillion = costOutputPerMillion,
                supportsReasoning = supportsReasoning,
                supportsTools = supportsTools,
                supportsVision = supportsVision,
                status = status,
                variants = variantsList,
            )

        /**
         * Selects the best default model strictly from models that are [isUsableNow].
         *
         * Priority:
         * 0. An explicit admin-chosen default (adminModels.isDefault = true), if still enabled/present.
         * 1. OpenCode's own built-in free model.
         * 2. Admin-provided models (provider `infinity-included`).
         * 3. BYOK / user-keyed provider models.
         *
         * Never selects an unconnected third-party provider even if its listed price is zero.
         */
        fun pickFirstRunFreeDefault(
            models: List<CachedCatalogModelEntity>,
            savedProviders: List<ProviderConfigEntity> = emptyList(),
            adminDefaultModelId: String? = null,
        ): CachedCatalogModelEntity? {
            val eligibleUsable = models.filter { m ->
                isUsableNow(m, savedProviders) &&
                    !m.status.equals("deprecated", ignoreCase = true) &&
                    !m.status.equals("retired", ignoreCase = true) &&
                    !m.status.equals("sunset", ignoreCase = true)
            }
            if (eligibleUsable.isEmpty()) return null
            if (!adminDefaultModelId.isNullOrBlank()) {
                eligibleUsable.firstOrNull {
                    IncludedModels.isIncludedProvider(it.providerId) && it.modelId == adminDefaultModelId
                }?.let { return it }
            }
            return eligibleUsable.firstOrNull { isOpenCodeBuiltInProvider(it.providerId) && it.isFree }
                ?: eligibleUsable.firstOrNull { IncludedModels.isIncludedProvider(it.providerId) }
                ?: eligibleUsable.firstOrNull {
                    !isOpenCodeBuiltInProvider(it.providerId) &&
                        !IncludedModels.isIncludedProvider(it.providerId)
                }
                ?: eligibleUsable.firstOrNull { it.isFree }
                ?: eligibleUsable.first()
        }

        /**
         * Resolves the effective model for chatting according to strict precedence:
         * 1. Explicit per-chat selection (either catalog provider+model or saved Room provider)
         * 2. Active project override (`ProjectModelOverrideEntity`)
         * 3. User-saved default `ProviderConfigEntity`
         * 4. Global persisted default catalog model (`defaultCatalogProviderId`/`defaultCatalogModelId`)
         * 5. Automatic first-run free model from OpenCode's live/cached catalog
         */
        fun resolveEffectiveModelTarget(
            chatCatalogProviderId: String?,
            chatCatalogModelId: String?,
            chatSavedProviderId: String?,
            projectOverride: ProjectModelOverrideEntity?,
            defaultCatalogProviderId: String,
            defaultCatalogModelId: String,
            savedProviders: List<ProviderConfigEntity>,
            catalogModels: List<CachedCatalogModelEntity>,
            includedModels: List<IncludedModel> = emptyList(),
        ): ActiveModelTarget? {
            fun matchCatalog(providerId: String, modelId: String): CachedCatalogModelEntity? =
                catalogModels.firstOrNull {
                    it.providerId.equals(providerId, ignoreCase = true) &&
                        it.modelId.equals(modelId, ignoreCase = true)
                }

            fun matchSavedByOpenCodeId(providerId: String): ProviderConfigEntity? =
                savedProviders.firstOrNull { it.openCodeProviderId.equals(providerId, ignoreCase = true) }

            fun includedDisplayName(providerId: String, modelId: String): String? =
                if (IncludedModels.isIncludedProvider(providerId)) {
                    includedModels.firstOrNull { it.id.equals(modelId, ignoreCase = true) }
                        ?.displayName
                        ?.takeIf { it.isNotBlank() }
                } else {
                    null
                }

            fun includedDisplayLabel(providerId: String, modelId: String): String? =
                includedDisplayName(providerId, modelId)
                    ?.let { "$INCLUDED_PROVIDER_DISPLAY_NAME · $it" }

            // 1a. Explicit per-chat catalog model
            if (!chatCatalogProviderId.isNullOrBlank() && !chatCatalogModelId.isNullOrBlank()) {
                val cat = matchCatalog(chatCatalogProviderId, chatCatalogModelId)
                val saved = matchSavedByOpenCodeId(chatCatalogProviderId)
                val modelName = cat?.modelName?.takeIf { it.isNotBlank() }
                    ?: includedDisplayName(chatCatalogProviderId, chatCatalogModelId)
                    ?: chatCatalogModelId
                return ActiveModelTarget(
                    openCodeProviderId = chatCatalogProviderId,
                    modelId = chatCatalogModelId,
                    displayLabel = cat?.let { "${it.providerName} · $modelName" }
                        ?: includedDisplayLabel(chatCatalogProviderId, chatCatalogModelId)
                        ?: "$chatCatalogProviderId · $modelName",
                    modelDisplayName = modelName,
                    isFree = cat?.isFree == true,
                    savedProvider = saved,
                    source = "chat",
                    contextWindow = cat?.contextWindow,
                    variants = cat?.variantsList.orEmpty(),
                    supportsReasoning = cat?.supportsReasoning == true,
                )
            }

            // 1b. Explicit per-chat saved provider
            if (!chatSavedProviderId.isNullOrBlank()) {
                val saved = savedProviders.firstOrNull { it.id == chatSavedProviderId }
                if (saved != null) {
                    val cat = matchCatalog(saved.openCodeProviderId, saved.modelId)
                    val modelName = cat?.modelName?.takeIf { it.isNotBlank() }
                        ?: saved.modelId.takeIf { it.isNotBlank() }
                        ?: saved.name
                    return ActiveModelTarget(
                        openCodeProviderId = saved.openCodeProviderId,
                        modelId = saved.modelId,
                        displayLabel = "${saved.name} · $modelName",
                        modelDisplayName = modelName,
                        isFree = cat?.isFree == true,
                        savedProvider = saved,
                        source = "chat",
                        contextWindow = cat?.contextWindow,
                        variants = cat?.variantsList.orEmpty(),
                    supportsReasoning = cat?.supportsReasoning == true,
                    )
                }
            }

            // 2. Per-project override
            if (projectOverride != null &&
                projectOverride.openCodeProviderId.isNotBlank() &&
                projectOverride.modelId.isNotBlank()
            ) {
                val cat = matchCatalog(projectOverride.openCodeProviderId, projectOverride.modelId)
                val saved = matchSavedByOpenCodeId(projectOverride.openCodeProviderId)
                val modelName = cat?.modelName?.takeIf { it.isNotBlank() }
                    ?: includedDisplayName(projectOverride.openCodeProviderId, projectOverride.modelId)
                    ?: projectOverride.modelId.takeIf { it.isNotBlank() }
                    ?: projectOverride.openCodeProviderId
                return ActiveModelTarget(
                    openCodeProviderId = projectOverride.openCodeProviderId,
                    modelId = projectOverride.modelId,
                    displayLabel = cat?.let { "${it.providerName} · $modelName" }
                        ?: includedDisplayLabel(projectOverride.openCodeProviderId, projectOverride.modelId)
                        ?: projectOverride.savedProviderConfigId?.takeIf { it.isNotBlank() }
                        ?: "${projectOverride.openCodeProviderId} · $modelName",
                    modelDisplayName = modelName,
                    isFree = cat?.isFree == true,
                    savedProvider = saved,
                    source = "project",
                    contextWindow = cat?.contextWindow,
                    variants = cat?.variantsList.orEmpty(),
                    supportsReasoning = cat?.supportsReasoning == true,
                )
            }

            // 3. Global persisted catalog default (set by user in Model Settings or first-run free picker)
            if (defaultCatalogProviderId.isNotBlank() && defaultCatalogModelId.isNotBlank()) {
                val cat = matchCatalog(defaultCatalogProviderId, defaultCatalogModelId)
                val saved = matchSavedByOpenCodeId(defaultCatalogProviderId)
                val modelName = cat?.modelName?.takeIf { it.isNotBlank() }
                    ?: includedDisplayName(defaultCatalogProviderId, defaultCatalogModelId)
                    ?: defaultCatalogModelId
                return ActiveModelTarget(
                    openCodeProviderId = defaultCatalogProviderId,
                    modelId = defaultCatalogModelId,
                    displayLabel = cat?.let { "${it.providerName} · $modelName" }
                        ?: includedDisplayLabel(defaultCatalogProviderId, defaultCatalogModelId)
                        ?: "$defaultCatalogProviderId · $modelName",
                    modelDisplayName = modelName,
                    isFree = cat?.isFree == true,
                    savedProvider = saved,
                    source = "default",
                    contextWindow = cat?.contextWindow,
                    variants = cat?.variantsList.orEmpty(),
                    supportsReasoning = cat?.supportsReasoning == true,
                )
            }

            // 4. Saved default provider in Room
            val savedDefault = savedProviders.firstOrNull { it.isDefault } ?: savedProviders.firstOrNull()
            if (savedDefault != null) {
                val cat = matchCatalog(savedDefault.openCodeProviderId, savedDefault.modelId)
                val modelName = cat?.modelName?.takeIf { it.isNotBlank() }
                    ?: savedDefault.modelId.takeIf { it.isNotBlank() }
                    ?: savedDefault.name
                return ActiveModelTarget(
                    openCodeProviderId = savedDefault.openCodeProviderId,
                    modelId = savedDefault.modelId,
                    displayLabel = "${savedDefault.name} · $modelName",
                    modelDisplayName = modelName,
                    isFree = cat?.isFree == true,
                    savedProvider = savedDefault,
                    source = "provider",
                    contextWindow = cat?.contextWindow,
                    variants = cat?.variantsList.orEmpty(),
                    supportsReasoning = cat?.supportsReasoning == true,
                )
            }

            // 5. Automatic first-run usable model from OpenCode catalog (never selects unconnected providers)
            val usableModel = pickFirstRunFreeDefault(
                catalogModels,
                savedProviders,
                includedModels.firstOrNull { it.enabled && it.isDefault }?.id,
            )
            if (usableModel != null) {
                return ActiveModelTarget(
                    openCodeProviderId = usableModel.providerId,
                    modelId = usableModel.modelId,
                    displayLabel = "${usableModel.providerName} · ${usableModel.modelName}",
                    modelDisplayName = usableModel.modelName,
                    isFree = usableModel.isFree,
                    usableNow = true,
                    savedProvider = matchSavedByOpenCodeId(usableModel.providerId),
                    source = "free-auto",
                    contextWindow = usableModel.contextWindow,
                    variants = usableModel.variantsList,
                    supportsReasoning = usableModel.supportsReasoning == true,
                )
            }

            return null
        }

        /**
         * Produces an explicit, honest explanation whenever the model catalog is empty.
         */
        fun emptyCatalogReason(
            isOnline: Boolean,
            lifecyclePhase: OpenCodeLifecyclePhase,
            isServerAlive: Boolean,
            lastCatalogError: String?,
            isRefreshing: Boolean,
            directChatMode: Boolean = false,
        ): String = when {
            isRefreshing -> if (directChatMode) "Loading models…" else "Loading models from OpenCode…"
            directChatMode -> "No models loaded yet. Use an Infinity Models model or connect an AI provider key in Providers."
            lifecyclePhase == OpenCodeLifecyclePhase.STARTING -> "OpenCode is starting up. Models will load automatically once ready."
            lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING -> "OpenCode is recovering from a restart. Models will reload once ready."
            !isServerAlive -> "OpenCode server is not ready yet. Check OpenCode Manager or tap Retry."
            !isOnline -> "Device is offline. Connect to the internet to query providers and refresh models."
            !lastCatalogError.isNullOrBlank() -> {
                if (lastCatalogError.contains("0 models across all catalog endpoints", ignoreCase = true) ||
                    lastCatalogError.contains("/api/model", ignoreCase = true)
                ) {
                    "No models loaded yet. Connect an AI provider or check internet access, then tap Retry Refresh."
                } else {
                    "Failed loading models from OpenCode: $lastCatalogError"
                }
            }
            else -> "OpenCode returned 0 available models. Pull to refresh or add an AI provider key."
        }
    }
}
