package com.infinitycode.ui.models

/**
 * Pure, Android-free decisions for the "Select model" sheet: visibility (hidden providers/models),
 * grouping, provider chips, search, subtitle parts and refresh-failure semantics.
 */

data class ModelPickerEntry(
    val providerId: String,
    val providerName: String,
    val modelId: String,
    val modelName: String,
    val contextWindow: Long? = null,
    val isFree: Boolean = false,
    val isDefault: Boolean = false,
    val description: String = "",
    val status: String? = null,
    /** e.g. "500K tokens/day" for admin-provided models. */
    val quotaLabel: String? = null,
    /** True when the included-models backend is unreachable (cached list still shown). */
    val unavailable: Boolean = false,
)

data class ModelPickerChip(
    /** Empty for the "All" chip. */
    val providerId: String,
    val providerName: String,
    val count: Int,
    val containsSelection: Boolean,
)

data class ModelPickerGroup(
    val providerId: String,
    val providerName: String,
    val models: List<ModelPickerEntry>,
)

data class ModelPickerView(
    val visibleModels: List<ModelPickerEntry>,
    val filteredModels: List<ModelPickerEntry>,
    val groups: List<ModelPickerGroup>,
    val chips: List<ModelPickerChip>,
    /** "" = All. */
    val activeProviderId: String,
    val showSearch: Boolean,
    val hiddenCount: Int,
)

data class ModelPickerUiState(
    val models: List<ModelPickerEntry> = emptyList(),
    val isRefreshing: Boolean = false,
    val errorText: String? = null,
) {
    /** A failed refresh keeps the previously known models usable and exposes the error. */
    fun afterRefreshFailure(message: String?): ModelPickerUiState =
        copy(isRefreshing = false, errorText = message)

    fun afterRefreshSuccess(models: List<ModelPickerEntry>): ModelPickerUiState =
        copy(models = models, isRefreshing = false, errorText = null)
}

object ModelPickerLogic {

    private val inactiveStatuses = setOf("deprecated", "retired", "sunset")

    /** 200000 -> "200K", 1048576 -> "1048K"; null/0 -> null. */
    fun formatContext(tokens: Long?): String? {
        if (tokens == null || tokens <= 0L) return null
        return if (tokens >= 1_000L) "${tokens / 1_000L}K" else "$tokens"
    }

    /** Semantic subtitle parts; the UI resolves labels from string resources. */
    data class SubtitleParts(
        val providerName: String,
        val contextK: String?,
        val isFree: Boolean,
        val isDefault: Boolean,
        val quotaLabel: String? = null,
        val unavailable: Boolean = false,
    )

    fun subtitleParts(entry: ModelPickerEntry): SubtitleParts = SubtitleParts(
        providerName = entry.providerName.ifBlank { entry.providerId },
        contextK = formatContext(entry.contextWindow),
        isFree = entry.isFree,
        isDefault = entry.isDefault,
        quotaLabel = entry.quotaLabel,
        unavailable = entry.unavailable,
    )

    fun isHidden(entry: ModelPickerEntry, hiddenProviderIds: Set<String>, hiddenModelIds: Set<String>): Boolean =
        entry.providerId in hiddenProviderIds || entry.modelId in hiddenModelIds

    fun build(
        models: List<ModelPickerEntry>,
        selectedProviderId: String?,
        selectedModelId: String?,
        rememberedProviderId: String,
        hiddenProviderIds: Set<String> = emptySet(),
        hiddenModelIds: Set<String> = emptySet(),
        query: String = "",
        freeOnly: Boolean = false,
    ): ModelPickerView {
        val hiddenCount = models.count { isHidden(it, hiddenProviderIds, hiddenModelIds) }
        val visible = models.filter { entry ->
            !isHidden(entry, hiddenProviderIds, hiddenModelIds) &&
                entry.status?.lowercase() !in inactiveStatuses &&
                (!freeOnly || entry.isFree)
        }

        // Group in the order providers first appear; models keep their input order.
        val groupOrder = LinkedHashMap<String, MutableList<ModelPickerEntry>>()
        for (entry in visible) {
            groupOrder.getOrPut(entry.providerId) { mutableListOf() } += entry
        }
        val groups = groupOrder.map { (providerId, list) ->
            ModelPickerGroup(
                providerId = providerId,
                providerName = list.first().providerName.ifBlank { providerId },
                models = list,
            )
        }

        val chips = if (groups.size < 2) {
            emptyList()
        } else {
            val selectedIsHere = { list: List<ModelPickerEntry> ->
                selectedModelId != null && list.any {
                    it.modelId == selectedModelId && (selectedProviderId == null || it.providerId == selectedProviderId)
                }
            }
            listOf(
                ModelPickerChip(
                    providerId = "",
                    providerName = "",
                    count = visible.size,
                    containsSelection = false,
                ),
            ) + groups.map { group ->
                ModelPickerChip(
                    providerId = group.providerId,
                    providerName = group.providerName,
                    count = group.models.size,
                    containsSelection = selectedIsHere(group.models),
                )
            }
        }

        // A remembered provider that is missing or hidden falls back to All.
        val activeProviderId = rememberedProviderId.takeIf { remembered ->
            remembered.isNotBlank() && chips.any { it.providerId == remembered }
        } ?: ""

        val q = query.trim().lowercase()
        val filtered = visible.filter { entry ->
            (activeProviderId.isEmpty() || entry.providerId == activeProviderId) &&
                (q.isEmpty() || entryMatches(entry, q))
        }

        val filteredGroups = filtered
            .groupBy { it.providerId }
            .map { (providerId, list) ->
                ModelPickerGroup(
                    providerId = providerId,
                    providerName = list.first().providerName.ifBlank { providerId },
                    models = list,
                )
            }

        return ModelPickerView(
            visibleModels = visible,
            filteredModels = filtered,
            groups = filteredGroups,
            chips = chips,
            activeProviderId = activeProviderId,
            showSearch = visible.size > 8,
            hiddenCount = hiddenCount,
        )
    }

    private fun entryMatches(entry: ModelPickerEntry, q: String): Boolean =
        entry.modelName.lowercase().contains(q) ||
            entry.modelId.lowercase().contains(q) ||
            entry.providerName.lowercase().contains(q) ||
            entry.description.lowercase().contains(q)
}