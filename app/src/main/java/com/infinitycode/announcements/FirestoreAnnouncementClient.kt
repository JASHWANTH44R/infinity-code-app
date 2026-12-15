package com.infinitycode.announcements

import com.infinitycode.BuildConfig
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class FirestoreAnnouncementFetchResult(
    val isSuccess: Boolean,
    val notices: List<AnnouncementNotice> = emptyList(),
    val httpCode: Int? = null,
    val errorSummary: String? = null,
    /** True only when Firestore rejected the ordered query because a composite index is missing. */
    val isIndexRequired: Boolean = false,
)

/**
 * Pure REST client for fetching public active announcements from Cloud Firestore without the
 * Firebase SDK, without authentication, and without transmitting any API key, token, cookie,
 * device identifier, or analytics header.
 *
 * Endpoint:
 * `POST https://firestore.googleapis.com/v1/projects/{PROJECT_ID}/databases/(default)/documents:runQuery`
 */
class FirestoreAnnouncementClient(
    private val projectId: String = BuildConfig.FIRESTORE_PROJECT_ID,
    private val endpointOverride: String? = null,
    private val httpClient: OkHttpClient = defaultZeroIdentityHttpClient(),
) {

    fun buildRunQueryUrl(): String {
        endpointOverride?.takeIf { it.isNotBlank() }?.let { return it }
        return "https://firestore.googleapis.com/v1/projects/$projectId/databases/(default)/documents:runQuery"
    }

    /**
     * Builds the official Firestore REST `:runQuery` JSON body:
     * `active == true`, ordered by `createdAt` descending, `limit = 5`.
     *
     * When [orderByCreatedAt] is false the `orderBy` clause is omitted. This is the fallback used
     * when the composite index (`active ASC, createdAt DESC`) has not been created yet: a plain
     * equality filter only needs Firestore's automatic single-field index, so the query still
     * succeeds. Results are then re-sorted client-side.
     */
    fun buildStructuredQueryBody(
        collectionId: String = COLLECTION_ANNOUNCEMENTS,
        limit: Int = DEFAULT_QUERY_LIMIT,
        orderByCreatedAt: Boolean = true,
    ): String {
        val structuredQuery = JSONObject().apply {
            put(
                "from",
                JSONArray().put(
                    JSONObject().put("collectionId", collectionId)
                )
            )
            put(
                "where",
                JSONObject().put(
                    "fieldFilter",
                    JSONObject().apply {
                        put("field", JSONObject().put("fieldPath", "active"))
                        put("op", "EQUAL")
                        put("value", JSONObject().put("booleanValue", true))
                    }
                )
            )
            if (orderByCreatedAt) {
                put(
                    "orderBy",
                    JSONArray().put(
                        JSONObject().apply {
                            put("field", JSONObject().put("fieldPath", "createdAt"))
                            put("direction", "DESCENDING")
                        }
                    )
                )
            }
            put("limit", limit)
        }
        return JSONObject().put("structuredQuery", structuredQuery).toString()
    }

    suspend fun fetchActiveAnnouncements(): FirestoreAnnouncementFetchResult = withContext(Dispatchers.IO) {
        val primaryRequest = requestFor(buildStructuredQueryBody(orderByCreatedAt = true))

        try {
            val primary = executeQuery(primaryRequest)
            // If Firestore rejects the ordered query because the admin composite index
            // (active ASC, createdAt DESC) has not been created yet, transparently fall back to
            // the un-ordered equality query (auto-indexed) and sort client-side. This keeps
            // announcements working instead of failing open until someone creates the index.
            if (primary.isIndexRequired) {
                val fallback = executeQuery(requestFor(buildStructuredQueryBody(orderByCreatedAt = false)))
                return@withContext fallback.copy(
                    notices = fallback.notices.sortedByDescending { it.createdAtMs }.take(DEFAULT_QUERY_LIMIT),
                )
            }
            return@withContext primary
        } catch (e: IOException) {
            FirestoreAnnouncementFetchResult(
                isSuccess = false,
                errorSummary = e.message ?: "Network error",
            )
        } catch (t: Throwable) {
            FirestoreAnnouncementFetchResult(
                isSuccess = false,
                errorSummary = t.message ?: "Unexpected error",
            )
        }
    }

    private fun requestFor(bodyJson: String): Request =
        Request.Builder()
            .url(buildRunQueryUrl())
            .header("Accept", "application/json")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

    private fun executeQuery(request: Request): FirestoreAnnouncementFetchResult =
        httpClient.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val needsIndex = response.code == 400 &&
                    rawBody.contains("requires an index", ignoreCase = true)
                return FirestoreAnnouncementFetchResult(
                    isSuccess = false,
                    httpCode = response.code,
                    errorSummary = if (needsIndex) {
                        "MISSING_INDEX"
                    } else {
                        "HTTP ${response.code}"
                    },
                    isIndexRequired = needsIndex,
                )
            }
            val parsed = parseRunQueryResponse(rawBody)
                ?: return FirestoreAnnouncementFetchResult(
                    isSuccess = false,
                    httpCode = response.code,
                    errorSummary = "Malformed Firestore response JSON",
                )
            FirestoreAnnouncementFetchResult(
                isSuccess = true,
                notices = parsed,
                httpCode = response.code,
            )
        }

    companion object {
        const val COLLECTION_ANNOUNCEMENTS = "announcements"
        const val DEFAULT_QUERY_LIMIT = 5
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultZeroIdentityHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .addNetworkInterceptor { chain ->
                    // Guarantee no ambient Authorization, API key, Cookie, or device User-Agent leaves the app.
                    val cleanReq = chain.request().newBuilder()
                        .removeHeader("Authorization")
                        .removeHeader("X-Goog-Api-Key")
                        .removeHeader("x-goog-api-key")
                        .removeHeader("Cookie")
                        .removeHeader("X-Firebase-Locale")
                        .removeHeader("X-Goog-Firebase-Installations-Auth")
                        .header("User-Agent", "InfinityCode-PublicNotices")
                        .build()
                    chain.proceed(cleanReq)
                }
                .build()

        /**
         * Parses a Firestore `:runQuery` JSON response into validated [AnnouncementNotice] items.
         * Returns `null` ONLY if the top-level JSON itself is completely invalid or an error payload;
         * individual malformed document rows inside a valid array are silently ignored.
         */
        fun parseRunQueryResponse(rawJson: String): List<AnnouncementNotice>? {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return null

            return runCatching {
                val rows = when {
                    trimmed.startsWith("[") -> JSONArray(trimmed)
                    trimmed.startsWith("{") -> {
                        val rootObj = JSONObject(trimmed)
                        if (rootObj.has("error")) return null
                        rootObj.optJSONArray("documents")
                            ?: JSONArray().put(rootObj)
                    }
                    else -> return null
                }

                val results = ArrayList<AnnouncementNotice>()
                for (i in 0 until rows.length()) {
                    val rowObj = rows.optJSONObject(i) ?: continue
                    if (rowObj.has("error")) return null
                    val docObj = rowObj.optJSONObject("document")
                        ?: if (rowObj.has("fields")) rowObj else continue

                    parseDocumentObject(docObj)?.let { results.add(it) }
                }
                results
            }.getOrNull()
        }

        private fun parseDocumentObject(docObj: JSONObject): AnnouncementNotice? {
            val fields = docObj.optJSONObject("fields") ?: return null

            // If `active` field is explicitly present and false, ignore the document.
            if (fields.has("active")) {
                val activeVal = parseBooleanField(fields.optJSONObject("active")) ?: return null
                if (!activeVal) return null
            }

            val docName = docObj.optString("name", "").trim()
            val idFromField = parseStringField(fields.optJSONObject("id"))?.trim().orEmpty()
            val id = idFromField.ifEmpty { docName.substringAfterLast('/').trim() }
            if (id.isEmpty()) return null

            val rawType = parseStringField(fields.optJSONObject("type"))
            val type = AnnouncementType.fromRaw(rawType) ?: return null

            val title = parseStringField(fields.optJSONObject("title"))?.trim().orEmpty()
            val message = parseStringField(fields.optJSONObject("message"))?.trim().orEmpty()
            if (title.isEmpty() || message.isEmpty()) return null

            val startsAtResult = parseOptionalTimestampField(fields, "startsAt")
            if (!startsAtResult.isValid) return null
            val endsAtResult = parseOptionalTimestampField(fields, "endsAt")
            if (!endsAtResult.isValid) return null

            val startsAtMs = startsAtResult.epochMs
            val endsAtMs = endsAtResult.epochMs
            if (startsAtMs != null && endsAtMs != null && endsAtMs < startsAtMs) {
                return null
            }

            val blocking = if (fields.has("blocking")) {
                parseBooleanField(fields.optJSONObject("blocking")) ?: return null
            } else {
                false
            }

            val minVersion = if (fields.has("minVersion")) {
                val minVerObj = fields.optJSONObject("minVersion")
                if (minVerObj == null || minVerObj.has("nullValue")) {
                    null
                } else {
                    val rawVer = parseStringField(minVerObj)
                        ?: parseLongField(minVerObj)?.toString()
                        ?: return null
                    val cleanedVer = rawVer.trim()
                    if (cleanedVer.isNotEmpty() && !AnnouncementVersionMatcher.isValidVersionSpec(cleanedVer)) {
                        return null
                    }
                    cleanedVer.ifEmpty { null }
                }
            } else {
                null
            }

            val createdAtResult = parseOptionalTimestampField(fields, "createdAt")
            val createdAtMs = createdAtResult.epochMs
                ?: parseIsoOrEpochString(docObj.optString("createTime", ""))
                ?: 0L

            return AnnouncementNotice(
                id = id,
                type = type,
                title = title,
                message = message,
                startsAtMs = startsAtMs,
                endsAtMs = endsAtMs,
                blocking = blocking,
                minVersion = minVersion,
                createdAtMs = createdAtMs,
            )
        }

        private data class OptionalTimestampResult(
            val isValid: Boolean,
            val epochMs: Long?,
        )

        private fun parseOptionalTimestampField(fields: JSONObject, key: String): OptionalTimestampResult {
            if (!fields.has(key)) return OptionalTimestampResult(isValid = true, epochMs = null)
            val valueObj = fields.optJSONObject(key) ?: return OptionalTimestampResult(isValid = false, epochMs = null)
            if (valueObj.has("nullValue")) return OptionalTimestampResult(isValid = true, epochMs = null)

            if (valueObj.has("timestampValue")) {
                val raw = valueObj.optString("timestampValue", "").trim()
                if (raw.isEmpty()) return OptionalTimestampResult(isValid = true, epochMs = null)
                val parsed = parseIsoOrEpochString(raw) ?: return OptionalTimestampResult(isValid = false, epochMs = null)
                return OptionalTimestampResult(isValid = true, epochMs = parsed)
            }
            if (valueObj.has("integerValue")) {
                val parsed = parseLongField(valueObj) ?: return OptionalTimestampResult(isValid = false, epochMs = null)
                val normalized = if (parsed in 1..99_999_999_999L) parsed * 1000L else parsed
                return OptionalTimestampResult(isValid = true, epochMs = normalized)
            }
            if (valueObj.has("stringValue")) {
                val raw = valueObj.optString("stringValue", "").trim()
                if (raw.isEmpty()) return OptionalTimestampResult(isValid = true, epochMs = null)
                val parsed = parseIsoOrEpochString(raw) ?: return OptionalTimestampResult(isValid = false, epochMs = null)
                return OptionalTimestampResult(isValid = true, epochMs = parsed)
            }
            return OptionalTimestampResult(isValid = false, epochMs = null)
        }

        private fun parseStringField(valueObj: JSONObject?): String? {
            if (valueObj == null || valueObj.has("nullValue")) return null
            if (!valueObj.has("stringValue")) return null
            return valueObj.optString("stringValue")
        }

        private fun parseBooleanField(valueObj: JSONObject?): Boolean? {
            if (valueObj == null || valueObj.has("nullValue")) return false
            if (!valueObj.has("booleanValue")) return null
            val raw = valueObj.opt("booleanValue")
            return when (raw) {
                is Boolean -> raw
                else -> null
            }
        }

        private fun parseLongField(valueObj: JSONObject?): Long? {
            if (valueObj == null || valueObj.has("nullValue")) return null
            if (!valueObj.has("integerValue")) return null
            val raw = valueObj.opt("integerValue")
            return when (raw) {
                is Number -> raw.toLong()
                is String -> raw.trim().toLongOrNull()
                else -> null
            }
        }

        internal fun parseIsoOrEpochString(raw: String): Long? {
            val cleaned = raw.trim()
            if (cleaned.isEmpty()) return null
            cleaned.toLongOrNull()?.let { numeric ->
                return if (numeric in 1..99_999_999_999L) numeric * 1000L else numeric
            }
            return runCatching { Instant.parse(cleaned).toEpochMilli() }.getOrElse {
                runCatching { OffsetDateTime.parse(cleaned).toInstant().toEpochMilli() }.getOrNull()
            }
        }
    }
}
