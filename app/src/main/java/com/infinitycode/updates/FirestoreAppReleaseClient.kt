package com.infinitycode.updates

import com.infinitycode.BuildConfig
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

interface AppReleaseSource {
    suspend fun fetchActiveReleases(): AppReleaseFetchResult
}

data class AppReleaseFetchResult(
    val isSuccess: Boolean,
    val releases: List<AppRelease> = emptyList(),
    val httpCode: Int? = null,
    val errorSummary: String? = null,
)

/**
 * Pure Firestore REST client for active app releases (public read, active == true).
 * No Firebase SDK or auth token is required by the app; the download URL itself is the
 * tokenized/public Storage URL stored by the admin panel.
 */
class FirestoreAppReleaseClient(
    private val projectId: String = BuildConfig.FIRESTORE_PROJECT_ID,
    private val endpointOverride: String? = null,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) : AppReleaseSource {
    override suspend fun fetchActiveReleases(): AppReleaseFetchResult = fetchActiveReleasesInternal()

    fun buildRunQueryUrl(): String {
        endpointOverride?.takeIf { it.isNotBlank() }?.let { return it }
        return "https://firestore.googleapis.com/v1/projects/$projectId/databases/(default)/documents:runQuery"
    }

    fun buildQueryBody(limit: Int = DEFAULT_QUERY_LIMIT): String {
        val structuredQuery = JSONObject().apply {
            put("from", JSONArray().put(JSONObject().put("collectionId", COLLECTION_APP_RELEASES)))
            put(
                "where",
                JSONObject().put(
                    "fieldFilter",
                    JSONObject().apply {
                        put("field", JSONObject().put("fieldPath", "active"))
                        put("op", "EQUAL")
                        put("value", JSONObject().put("booleanValue", true))
                    },
                ),
            )
            put("limit", limit)
        }
        return JSONObject().put("structuredQuery", structuredQuery).toString()
    }

    private suspend fun fetchActiveReleasesInternal(): AppReleaseFetchResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(buildRunQueryUrl())
                .header("Accept", "application/json")
                .post(buildQueryBody().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext AppReleaseFetchResult(
                        isSuccess = false,
                        httpCode = response.code,
                        errorSummary = "HTTP ${response.code}",
                    )
                }
                val parsed = parseRunQueryResponse(rawBody)
                    ?: return@withContext AppReleaseFetchResult(
                        isSuccess = false,
                        httpCode = response.code,
                        errorSummary = "Malformed Firestore response JSON",
                    )
                AppReleaseFetchResult(isSuccess = true, releases = parsed, httpCode = response.code)
            }
        } catch (e: IOException) {
            AppReleaseFetchResult(isSuccess = false, errorSummary = e.message ?: "Network error")
        } catch (t: Throwable) {
            AppReleaseFetchResult(isSuccess = false, errorSummary = t.message ?: "Unexpected error")
        }
    }

    companion object {
        const val COLLECTION_APP_RELEASES = "appReleases"
        const val DEFAULT_QUERY_LIMIT = 100
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(false) // never downgrade https -> http
                .addNetworkInterceptor { chain ->
                    val clean = chain.request().newBuilder()
                        .removeHeader("Authorization")
                        .removeHeader("Cookie")
                        .header("User-Agent", "InfinityCode-Updater")
                        .build()
                    chain.proceed(clean)
                }
                .build()

        fun parseRunQueryResponse(rawJson: String): List<AppRelease>? {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return null
            return runCatching {
                val rows = when {
                    trimmed.startsWith("[") -> JSONArray(trimmed)
                    trimmed.startsWith("{") -> {
                        val obj = JSONObject(trimmed)
                        if (obj.has("error")) return null
                        obj.optJSONArray("documents") ?: JSONArray().put(obj)
                    }
                    else -> return null
                }
                val result = ArrayList<AppRelease>()
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    if (row.has("error")) return null
                    val doc = row.optJSONObject("document") ?: if (row.has("fields")) row else continue
                    parseDocument(doc)?.let { result.add(it) }
                }
                result
            }.getOrNull()
        }

        private fun parseDocument(doc: JSONObject): AppRelease? {
            val fields = doc.optJSONObject("fields") ?: return null
            if (parseBoolean(fields.optJSONObject("active")) != true) return null
            val versionCode = parseInt(fields.optJSONObject("versionCode")) ?: return null
            val versionName = parseString(fields.optJSONObject("versionName"))?.trim().orEmpty()
            val changelog = parseStringArray(fields.optJSONObject("changelog")).orEmpty()
            val downloadUrl = parseString(fields.optJSONObject("downloadUrl"))?.trim().orEmpty()
            val fileSizeBytes = parseLong(fields.optJSONObject("fileSizeBytes")) ?: return null
            val sha256 = parseString(fields.optJSONObject("sha256"))?.trim()?.lowercase(Locale.US).orEmpty()
            val isCritical = parseBoolean(fields.optJSONObject("isCritical")) ?: false
            val minSupported = parseInt(fields.optJSONObject("minSupportedVersionCode")) ?: 0
            val isBeta = parseBoolean(fields.optJSONObject("isBeta")) ?: false
            val createdAtMs = parseTimestampMs(fields.optJSONObject("createdAt")) ?: 0L
            val release = AppRelease(
                versionCode = versionCode,
                versionName = versionName,
                changelog = changelog,
                downloadUrl = downloadUrl,
                fileSizeBytes = fileSizeBytes,
                sha256 = sha256,
                isCritical = isCritical,
                minSupportedVersionCode = minSupported,
                isBeta = isBeta,
                createdAtMs = createdAtMs,
                active = true,
            )
            return release.takeIf { it.isValid() }
        }

        private fun parseString(obj: JSONObject?): String? {
            if (obj == null || obj.has("nullValue")) return null
            return if (obj.has("stringValue")) obj.optString("stringValue") else null
        }

        private fun parseBoolean(obj: JSONObject?): Boolean? {
            if (obj == null || obj.has("nullValue")) return null
            if (!obj.has("booleanValue")) return null
            return obj.opt("booleanValue") as? Boolean
        }

        private fun parseInt(obj: JSONObject?): Int? = parseLong(obj)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

        private fun parseLong(obj: JSONObject?): Long? {
            if (obj == null || obj.has("nullValue")) return null
            if (!obj.has("integerValue")) return null
            return when (val raw = obj.opt("integerValue")) {
                is Number -> raw.toLong()
                is String -> raw.trim().toLongOrNull()
                else -> null
            }
        }

        private fun parseStringArray(obj: JSONObject?): List<String>? {
            if (obj == null || obj.has("nullValue")) return null
            val arrayValue = obj.optJSONObject("arrayValue") ?: return null
            val values = arrayValue.optJSONArray("values") ?: return emptyList()
            val result = ArrayList<String>(values.length())
            for (i in 0 until values.length()) {
                parseString(values.optJSONObject(i))?.let { result.add(it) }
            }
            return result
        }

        private fun parseTimestampMs(obj: JSONObject?): Long? {
            if (obj == null || obj.has("nullValue")) return null
            val raw = obj.optString("timestampValue", "").trim()
            if (raw.isEmpty()) return null
            return runCatching { java.time.Instant.parse(raw).toEpochMilli() }.getOrNull()
        }
    }
}
