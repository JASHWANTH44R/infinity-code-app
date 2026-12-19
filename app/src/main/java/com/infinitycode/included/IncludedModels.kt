package com.infinitycode.included

import com.infinitycode.BuildConfig
import com.infinitycode.data.db.CachedCatalogModelEntity
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Hidden OpenCode provider id that fronts admin-provided models through the Supabase proxy. */
const val INCLUDED_PROVIDER_ID = "infinity-included"

/** User-facing section label used in the model picker / model settings. */
const val INCLUDED_PROVIDER_DISPLAY_NAME = "Included with your account"

data class IncludedModel(
    val id: String,
    val displayName: String,
    val enabled: Boolean,
    val dailyTokenQuotaPerUser: Long,
    val createdAt: String = "",
    val isDefault: Boolean = false,
    /** Optional real metadata stored on the admin model entry (never fabricated). */
    val contextWindow: Long? = null,
    val maxOutputTokens: Long? = null,
    val supportsTools: Boolean? = null,
    val supportsVision: Boolean? = null,
    val supportsReasoning: Boolean? = null,
    val status: String? = null,
)

enum class IncludedModelsAvailability { IDLE, LOADING, AVAILABLE, UNAVAILABLE }

data class IncludedModelsState(
    val models: List<IncludedModel> = emptyList(),
    val availability: IncludedModelsAvailability = IncludedModelsAvailability.IDLE,
    val lastSyncedAtMs: Long = 0L,
    val errorMessage: String? = null,
    val sessionReady: Boolean = false,
) {
    val enabledModels: List<IncludedModel> get() = models.filter { it.enabled }
    val unavailable: Boolean get() = availability == IncludedModelsAvailability.UNAVAILABLE
}

object IncludedModels {

    fun isConfigured(): Boolean =
        BuildConfig.SUPABASE_URL.isNotBlank() && BuildConfig.SUPABASE_PUBLISHABLE_KEY.isNotBlank()

    fun isIncludedProvider(providerId: String?): Boolean =
        providerId?.trim()?.equals(INCLUDED_PROVIDER_ID, ignoreCase = true) == true

    fun chatProxyBaseUrl(supabaseUrl: String = BuildConfig.SUPABASE_URL): String {
        val base = supabaseUrl.trim().trimEnd('/')
        return if (base.isBlank()) "" else "$base/functions/v1/chat-proxy/v1"
    }

    fun formatDailyQuota(tokens: Long): String {
        if (tokens <= 0L) return "0 tokens/day"
        return when {
            tokens >= 1_000_000_000L -> "${trimDecimal(tokens / 1_000_000_000.0)}B tokens/day"
            tokens >= 1_000_000L -> "${trimDecimal(tokens / 1_000_000.0)}M tokens/day"
            tokens >= 1_000L -> "${trimDecimal(tokens / 1_000.0)}K tokens/day"
            else -> "$tokens tokens/day"
        }
    }

    private fun trimDecimal(value: Double): String {
        val rounded = Math.round(value * 10.0) / 10.0
        return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString()
        else String.format(Locale.US, "%.1f", rounded)
    }

    fun quotaLabelFor(modelId: String, models: List<IncludedModel>): String? =
        models.firstOrNull { it.id == modelId && it.enabled }?.let {
            formatDailyQuota(it.dailyTokenQuotaPerUser)
        }

    fun parseAdminModelRecord(obj: JSONObject?): IncludedModel? {
        if (obj == null) return null
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return null
        val displayName = obj.optString("displayName", "").trim().ifEmpty { "Included model" }
        val enabled = obj.optBoolean("enabled", false)
        val quota = obj.optLong("dailyTokenQuotaPerUser", 0L)
        if (quota <= 0L) return null
        val createdAt = obj.optString("createdAt", "")
        val isDefault = obj.optBoolean("isDefault", false)
        return IncludedModel(
            id = id,
            displayName = displayName,
            enabled = enabled,
            dailyTokenQuotaPerUser = quota,
            createdAt = createdAt,
            isDefault = isDefault,
            contextWindow = optionalPositiveLong(obj, "contextWindow"),
            maxOutputTokens = optionalPositiveLong(obj, "maxOutputTokens"),
            supportsTools = optionalBoolean(obj, "supportsTools"),
            supportsVision = optionalBoolean(obj, "supportsVision"),
            supportsReasoning = optionalBoolean(obj, "supportsReasoning"),
            status = optionalNonBlankString(obj, "status"),
        )
    }

    private fun optionalPositiveLong(obj: JSONObject, key: String): Long? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.optLong(key, 0L)
        return value.takeIf { it > 0L }
    }

    private fun optionalBoolean(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.optBoolean(key)
    }

    private fun optionalNonBlankString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.optString(key, "").trim().takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.putNullable(key: String, value: Any?): JSONObject =
        put(key, value ?: JSONObject.NULL)

    fun parseAdminModelsJson(raw: String): List<IncludedModel> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val array = JSONArray(trimmed)
        val result = ArrayList<IncludedModel>(array.length())
        for (i in 0 until array.length()) {
            parseAdminModelRecord(array.optJSONObject(i))?.let { result.add(it) }
        }
        return result
    }

    fun toCacheJson(models: List<IncludedModel>): String {
        val array = JSONArray()
        for (model in models) {
            array.put(
                JSONObject()
                    .put("id", model.id)
                    .put("displayName", model.displayName)
                    .put("enabled", model.enabled)
                    .put("dailyTokenQuotaPerUser", model.dailyTokenQuotaPerUser)
                    .put("createdAt", model.createdAt)
                    .put("isDefault", model.isDefault)
                    .putNullable("contextWindow", model.contextWindow)
                    .putNullable("maxOutputTokens", model.maxOutputTokens)
                    .putNullable("supportsTools", model.supportsTools)
                    .putNullable("supportsVision", model.supportsVision)
                    .putNullable("supportsReasoning", model.supportsReasoning)
                    .putNullable("status", model.status),
            )
        }
        return array.toString()
    }

    fun fromCacheJson(raw: String?): List<IncludedModel> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { parseAdminModelsJson(raw) }.getOrDefault(emptyList())
    }

    fun toEntity(model: IncludedModel, nowMs: Long = System.currentTimeMillis()): CachedCatalogModelEntity =
        CachedCatalogModelEntity(
            compositeId = "$INCLUDED_PROVIDER_ID/${model.id}",
            providerId = INCLUDED_PROVIDER_ID,
            providerName = INCLUDED_PROVIDER_DISPLAY_NAME,
            modelId = model.id,
            modelName = model.displayName,
            isFree = false,
            isConnected = true,
            usableNow = true,
            requiresApiKey = false,
            contextWindow = model.contextWindow,
            maxOutputTokens = model.maxOutputTokens,
            costInputPerMillion = null,
            costOutputPerMillion = null,
            supportsReasoning = model.supportsReasoning,
            supportsTools = model.supportsTools,
            supportsVision = model.supportsVision,
            status = model.status,
            variantsCsv = "",
            fetchedAtMs = nowMs,
        )

    /**
     * Overlays enabled admin-provided models on top of the OpenCode catalog, always in a
     * clearly labeled section at the top. Stale included rows in [base] are removed first so
     * disabling/deleting a model removes it immediately.
     */
    fun mergeCatalog(
        base: List<CachedCatalogModelEntity>,
        included: List<IncludedModel>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<CachedCatalogModelEntity> {
        val cleanedBase = base.filterNot { isIncludedProvider(it.providerId) }
        val includedEntities = included
            .filter { it.enabled }
            .sortedBy { it.displayName.lowercase(Locale.US) }
            .map { toEntity(it, nowMs) }
        return includedEntities + cleanedBase
    }

    fun applyRealtimeEvent(
        current: List<IncludedModel>,
        type: String,
        record: IncludedModel?,
        oldId: String?,
    ): List<IncludedModel> {
        val normalizedType = type.trim().uppercase(Locale.US)
        val targetId = record?.id ?: oldId?.trim().orEmpty()
        if (targetId.isEmpty()) return current
        return when (normalizedType) {
            "DELETE" -> current.filterNot { it.id == targetId }
            "INSERT", "UPDATE" -> {
                if (record == null) return current
                val existingIndex = current.indexOfFirst { it.id == record.id }
                if (existingIndex >= 0) {
                    current.toMutableList().also { it[existingIndex] = record }
                } else {
                    current + record
                }
            }
            else -> current
        }
    }

    fun findModel(models: List<IncludedModel>, modelId: String?): IncludedModel? =
        models.firstOrNull { it.id == modelId }
}
