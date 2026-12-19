package com.infinitycode.included

/**
 * Maps the Edge Function's typed OpenAI-compatible errors to exact user-facing chat messages.
 * OpenCode may wrap the provider error body with surrounding text, so detection is substring-based.
 */
object IncludedModelErrors {
    const val QUOTA_EXCEEDED_MESSAGE =
        "Daily limit reached for this model — try again tomorrow, or use your own key"
    const val MODEL_DISABLED_MESSAGE =
        "This model is currently unavailable because it was disabled by the administrator."
    const val MODEL_NOT_FOUND_MESSAGE =
        "This included model is no longer available. Pick another model."
    const val RATE_LIMITED_MESSAGE =
        "Too many requests — please wait a moment and try again."
    const val TEMPORARILY_UNAVAILABLE_MESSAGE =
        "Included models are temporarily unavailable. Your own providers and OpenCode free models still work."

    fun humanize(raw: String?): String? {
        if (raw.isNullOrBlank()) return raw
        val text = raw
        val lower = text.lowercase()
        return when {
            text.contains(QUOTA_EXCEEDED_MESSAGE, ignoreCase = false) ||
                lower.contains("daily_quota_exceeded") ||
                lower.contains("quota_exceeded") ||
                lower.contains("daily limit reached") -> QUOTA_EXCEEDED_MESSAGE

            lower.contains("model_disabled") -> MODEL_DISABLED_MESSAGE
            lower.contains("model_not_found") -> MODEL_NOT_FOUND_MESSAGE
            lower.contains("rate_limited") || lower.contains("too many requests") -> RATE_LIMITED_MESSAGE
            lower.contains("model_not_configured") ||
                lower.contains("service_unavailable") ||
                lower.contains("upstream_unavailable") ||
                lower.contains("temporarily unavailable") -> TEMPORARILY_UNAVAILABLE_MESSAGE
            else -> text
        }
    }
}
