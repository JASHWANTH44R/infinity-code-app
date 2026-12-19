package com.infinitycode.included

import com.infinitycode.BuildConfig
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class UnauthorizedException(message: String = "Session token was rejected") : IOException(message)

/** Reads the public adminModels catalog with the user's Supabase session token (RLS applies). */
class SupabaseIncludedModelsApi(
    private val baseUrl: String = BuildConfig.SUPABASE_URL.trim().trimEnd('/'),
    private val publishableKey: String = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim(),
    private val executor: HttpJsonExecutor = OkHttpJsonExecutor(),
) {
    suspend fun fetchAdminModels(session: SupabaseSession): List<IncludedModel> =
        withContext(Dispatchers.IO) {
            if (baseUrl.isBlank() || publishableKey.isBlank()) {
                throw IOException("Supabase backend is not configured in this build.")
            }
            val url = "$baseUrl/rest/v1/adminModels" +
                "?select=id,displayName,enabled,dailyTokenQuotaPerUser,createdAt," +
                "isDefault,contextWindow,maxOutputTokens,supportsTools,supportsVision," +
                "supportsReasoning,status&order=createdAt.asc"
            val result = executor.execute(
                method = "GET",
                url = url,
                headers = mapOf(
                    "apikey" to publishableKey,
                    "Authorization" to "Bearer ${session.accessToken}",
                    "Accept" to "application/json",
                ),
                body = null,
            )
            if (result.status == 401 || result.status == 403) {
                throw UnauthorizedException("Models catalog request was rejected (HTTP ${result.status}).")
            }
            if (result.status !in 200..299) {
                throw IOException("Models backend returned HTTP ${result.status}.")
            }
            IncludedModels.parseAdminModelsJson(result.body)
        }
}
