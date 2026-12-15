package com.infinitycode.announcements

import com.infinitycode.data.db.CachedAnnouncementEntity
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class AnnouncementType(val id: String) {
    UPDATE("update"),
    INFO("info"),
    MAINTENANCE("maintenance");

    companion object {
        fun fromRaw(raw: String?): AnnouncementType? {
            val normalized = raw?.trim()?.lowercase(Locale.US) ?: return null
            return entries.firstOrNull { it.id == normalized }
        }
    }
}

data class AnnouncementNotice(
    val id: String,
    val type: AnnouncementType,
    val title: String,
    val message: String,
    val startsAtMs: Long? = null,
    val endsAtMs: Long? = null,
    val blocking: Boolean = false,
    val minVersion: String? = null,
    val createdAtMs: Long = 0L,
) {
    fun isWithinTimeWindow(nowMs: Long): Boolean {
        if (startsAtMs != null && endsAtMs != null && endsAtMs < startsAtMs) {
            return false
        }
        if (startsAtMs != null && nowMs < startsAtMs) {
            return false
        }
        if (endsAtMs != null && nowMs >= endsAtMs) {
            return false
        }
        return true
    }

    fun appliesToAppVersion(appVersionName: String): Boolean =
        AnnouncementVersionMatcher.applies(appVersionName = appVersionName, minVersion = minVersion)

    fun isApplicableNow(nowMs: Long, appVersionName: String): Boolean =
        isWithinTimeWindow(nowMs) && appliesToAppVersion(appVersionName)

    fun formattedEndsAtUtc(): String? {
        val end = endsAtMs ?: return null
        return runCatching {
            val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.US)
                .withZone(ZoneOffset.UTC)
            formatter.format(Instant.ofEpochMilli(end))
        }.getOrNull()
    }

    fun toCachedEntity(fetchedAtMs: Long): CachedAnnouncementEntity =
        CachedAnnouncementEntity(
            id = id,
            type = type.id,
            title = title,
            message = message,
            startsAtMs = startsAtMs,
            endsAtMs = endsAtMs,
            blocking = blocking,
            minVersion = minVersion,
            createdAtMs = createdAtMs,
            fetchedAtMs = fetchedAtMs,
        )

    companion object {
        fun fromCachedEntity(entity: CachedAnnouncementEntity): AnnouncementNotice? {
            val parsedType = AnnouncementType.fromRaw(entity.type) ?: return null
            if (entity.id.isBlank() || entity.title.isBlank() || entity.message.isBlank()) return null
            if (entity.startsAtMs != null && entity.endsAtMs != null && entity.endsAtMs < entity.startsAtMs) {
                return null
            }
            if (!AnnouncementVersionMatcher.isValidVersionSpec(entity.minVersion)) {
                return null
            }
            return AnnouncementNotice(
                id = entity.id,
                type = parsedType,
                title = entity.title,
                message = entity.message,
                startsAtMs = entity.startsAtMs,
                endsAtMs = entity.endsAtMs,
                blocking = entity.blocking,
                minVersion = entity.minVersion,
                createdAtMs = entity.createdAtMs,
            )
        }
    }
}

object AnnouncementVersionMatcher {
    private val VERSION_SPEC_REGEX = Regex("""^(<=|>=|<|>|=)?\s*v?(\d+(?:\.\d+)*)(?:[-+][A-Za-z0-9._-]+)?$""")

    fun isValidVersionSpec(minVersion: String?): Boolean {
        val cleaned = minVersion?.trim().orEmpty()
        if (cleaned.isEmpty()) return true
        return VERSION_SPEC_REGEX.matches(cleaned)
    }

    /**
     * Checks whether [minVersion] applies to [appVersionName]:
     * - Blank or null [minVersion] applies to all app versions (`true`).
     * - Malformed [minVersion] returns `false`.
     * - If an explicit operator (`<`, `<=`, `>`, `>=`, `=`) is prefixed, evaluates that operator.
     * - For plain version strings (e.g. `"1.0"` or `"1.2.0"`), checks `appVersion >= minVersion`.
     */
    fun applies(appVersionName: String, minVersion: String?): Boolean {
        val cleanedSpec = minVersion?.trim().orEmpty()
        if (cleanedSpec.isEmpty()) return true

        val specMatch = VERSION_SPEC_REGEX.matchEntire(cleanedSpec) ?: return false
        val operator = specMatch.groupValues[1]
        val targetParts = parseNumericParts(specMatch.groupValues[2]) ?: return false
        val appParts = parseNumericParts(appVersionName) ?: return false

        val cmp = compareParts(appParts, targetParts)
        return when (operator) {
            "<" -> cmp < 0
            "<=" -> cmp <= 0
            ">" -> cmp > 0
            ">=" -> cmp >= 0
            "=" -> cmp == 0
            else -> cmp >= 0
        }
    }

    fun compareSemanticVersions(left: String, right: String): Int {
        val l = parseNumericParts(left) ?: return 0
        val r = parseNumericParts(right) ?: return 0
        return compareParts(l, r)
    }

    private fun parseNumericParts(raw: String): List<Int>? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .trim()
        if (cleaned.isEmpty()) return null
        val tokens = cleaned.split('.')
        val parts = tokens.map { it.toIntOrNull() ?: return null }
        return if (parts.isEmpty()) null else parts
    }

    private fun compareParts(left: List<Int>, right: List<Int>): Int {
        val maxLen = maxOf(left.size, right.size)
        for (i in 0 until maxLen) {
            val l = left.getOrElse(i) { 0 }
            val r = right.getOrElse(i) { 0 }
            if (l != r) return l.compareTo(r)
        }
        return 0
    }
}

data class AnnouncementUiState(
    val bannerNotices: List<AnnouncementNotice> = emptyList(),
    val blockingMaintenanceNotice: AnnouncementNotice? = null,
    val isRefreshing: Boolean = false,
    val isUsingOfflineCache: Boolean = false,
    val lastFetchSucceeded: Boolean = false,
    val lastRefreshedAtMs: Long = 0L,
    val lastHttpStatus: Int? = null,
    val lastErrorSummary: String? = null,
)
