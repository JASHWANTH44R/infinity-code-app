package com.infinitycode.model

/**
 * User-facing reasoning/thinking variant labels. OpenCode variant ids are normally short
 * tokens such as `low`, `medium`, `high`, `xhigh`, `max`; malformed/placeholder strings
 * (for example `# ok`) must never be rendered as a chip value.
 */
object ReasoningVariantLabels {
    private val VALID_VARIANT = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,32}$")

    fun sanitize(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        return clean.takeIf { it.isNotEmpty() && VALID_VARIANT.matches(it) }
    }

    fun isValid(raw: String?): Boolean = sanitize(raw) != null

    fun label(raw: String?): String {
        val clean = sanitize(raw) ?: return "Default"
        return clean.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase() else ch.toString()
        }
    }
}

/** Clean, human-readable chat status strings (never interpolate internal model/session ids). */
object ChatStatusLabels {
    const val WAITING_FOR_RESPONSE = "Waiting for a response…"
    const val WAITING_FOR_MODEL = "Waiting for the model to answer…"
    const val THINKING = "Thinking…"
}
