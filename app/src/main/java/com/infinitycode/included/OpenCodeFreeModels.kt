package com.infinitycode.included

import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.db.CachedCatalogModelEntity
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * One row of the OpenCode free-model visibility allowlist (admin-controlled).
 * This is separate from admin-provided paid models: no key, no proxy, pure curation.
 */
data class OpenCodeFreeModelEntry(
    val modelId: String,
    val displayNameOverride: String? = null,
    val enabled: Boolean = true,
    val createdAt: String = "",
)

enum class OpenCodeFreeModelsAvailability { IDLE, LOADING, AVAILABLE, UNAVAILABLE }

data class OpenCodeFreeModelsState(
    val entries: List<OpenCodeFreeModelEntry> = emptyList(),
    val availability: OpenCodeFreeModelsAvailability = OpenCodeFreeModelsAvailability.IDLE,
    val lastSyncedAtMs: Long = 0L,
    val errorMessage: String? = null,
) {
    val enabledEntries: List<OpenCodeFreeModelEntry> get() = entries.filter { it.enabled }
    val unavailable: Boolean get() = availability == OpenCodeFreeModelsAvailability.UNAVAILABLE
}

object OpenCodeFreeModels {
    fun parseEntry(obj: JSONObject?): OpenCodeFreeModelEntry? {
        if (obj == null) return null
        val modelId = obj.optString("modelId", "").trim()
        if (modelId.isEmpty()) return null
        val override = if (obj.has("displayNameOverride") && !obj.isNull("displayNameOverride")) {
            obj.optString("displayNameOverride", "").trim().takeIf { it.isNotEmpty() }
        } else null
        val enabled = obj.optBoolean("enabled", true)
        val createdAt = obj.optString("createdAt", "")
        return OpenCodeFreeModelEntry(modelId, override, enabled, createdAt)
    }

    fun parseJson(raw: String): List<OpenCodeFreeModelEntry> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val array = JSONArray(trimmed)
        val result = ArrayList<OpenCodeFreeModelEntry>(array.length())
        for (i in 0 until array.length()) {
            parseEntry(array.optJSONObject(i))?.let { result.add(it) }
        }
        return result
    }

    fun toCacheJson(entries: List<OpenCodeFreeModelEntry>): String {
        val array = JSONArray()
        for (entry in entries) {
            val obj = JSONObject()
                .put("modelId", entry.modelId)
                .put("enabled", entry.enabled)
                .put("createdAt", entry.createdAt)
            if (entry.displayNameOverride != null) {
                obj.put("displayNameOverride", entry.displayNameOverride)
            } else {
                obj.put("displayNameOverride", JSONObject.NULL)
            }
            array.put(obj)
        }
        return array.toString()
    }

    fun fromCacheJson(raw: String?): List<OpenCodeFreeModelEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { parseJson(raw) }.getOrDefault(emptyList())
    }

    fun applyRealtimeEvent(
        current: List<OpenCodeFreeModelEntry>,
        type: String,
        record: OpenCodeFreeModelEntry?,
        oldId: String?,
    ): List<OpenCodeFreeModelEntry> {
        val normalized = type.trim().uppercase(Locale.US)
        val targetId = record?.modelId ?: oldId?.trim().orEmpty()
        if (targetId.isEmpty()) return current
        return when (normalized) {
            "DELETE" -> current.filterNot { it.modelId == targetId }
            "INSERT", "UPDATE" -> {
                if (record == null) return current
                val index = current.indexOfFirst { it.modelId == record.modelId }
                if (index >= 0) {
                    current.toMutableList().also { it[index] = record }
                } else {
                    current + record
                }
            }
            else -> current
        }
    }

    /**
     * Cross-references OpenCode's own live/cached catalog with the admin allowlist:
     * - only provider "opencode" free models are gated (BYOK and other providers untouched),
     * - a free model is kept only if an enabled allowlist row has the exact same modelId,
     * - displayNameOverride replaces the display name when present.
     */
    fun applyAllowlist(
        models: List<CachedCatalogModelEntity>,
        entries: List<OpenCodeFreeModelEntry>,
    ): List<CachedCatalogModelEntity> {
        val allowedById = entries
            .filter { it.enabled }
            .associateBy { it.modelId }
        return models.mapNotNull { model ->
            if (!ModelCatalogRepository.isOpenCodeFreeModel(model)) {
                model
            } else {
                val entry = allowedById[model.modelId] ?: return@mapNotNull null
                val override = entry.displayNameOverride?.trim()?.takeIf { it.isNotEmpty() }
                model.copy(
                    modelName = override ?: model.modelName,
                    usableNow = true,
                )
            }
        }
    }

    fun enabledCount(entries: List<OpenCodeFreeModelEntry>): Int = entries.count { it.enabled }

    fun allowedMatchCount(
        models: List<CachedCatalogModelEntity>,
        entries: List<OpenCodeFreeModelEntry>,
    ): Int {
        val allowed = entries.filter { it.enabled }.map { it.modelId }.toSet()
        if (allowed.isEmpty()) return 0
        return models.count { ModelCatalogRepository.isOpenCodeFreeModel(it) && it.modelId in allowed }
    }
}
