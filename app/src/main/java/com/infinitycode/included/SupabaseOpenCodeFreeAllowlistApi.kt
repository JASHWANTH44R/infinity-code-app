package com.infinitycode.included

import com.infinitycode.BuildConfig
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reads the public OpenCode free-model allowlist with the user's Supabase session token (RLS applies). */
class SupabaseOpenCodeFreeAllowlistApi(
    private val baseUrl: String = BuildConfig.SUPABASE_URL.trim().trimEnd('/'),
    private val publishableKey: String = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim(),
    private val executor: HttpJsonExecutor = OkHttpJsonExecutor(),
) {
    suspend fun fetchAllowlist(accessToken: String): List<OpenCodeFreeModelEntry> =
        withContext(Dispatchers.IO) {
            if (baseUrl.isBlank() || publishableKey.isBlank()) {
                throw IOException("Supabase backend is not configured in this build.")
            }
            if (accessToken.isBlank()) throw UnauthorizedException("Missing session token.")
            val url = "$baseUrl/rest/v1/openCodeModelAllowlist" +
                "?select=modelId,displayNameOverride,enabled,createdAt&order=createdAt.asc"
            val result = executor.execute(
                method = "GET",
                url = url,
                headers = mapOf(
                    "apikey" to publishableKey,
                    "Authorization" to "Bearer $accessToken",
                    "Accept" to "application/json",
                ),
                body = null,
            )
            if (result.status == 401 || result.status == 403) {
                throw UnauthorizedException("Allowlist request was rejected (HTTP ${result.status}).")
            }
            if (result.status !in 200..299) {
                throw IOException("Models backend returned HTTP ${result.status}.")
            }
            OpenCodeFreeModels.parseJson(result.body)
        }
}
