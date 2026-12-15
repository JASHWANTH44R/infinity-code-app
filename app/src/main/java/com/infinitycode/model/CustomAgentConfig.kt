package com.infinitycode.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

enum class CustomAgentScopeMode(
    val id: String,
    val displayName: String,
    val subtitle: String,
) {
    PRIMARY("primary", "Primary", "Runs as the main chat assistant"),
    SUBAGENT("subagent", "Subagent", "Helper invoked via @mention or subagent tool"),
    ALL("all", "All", "Can run both as primary agent and subagent");

    companion object {
        fun fromId(id: String?): CustomAgentScopeMode =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: PRIMARY
    }
}

/**
 * User-defined custom OpenCode agent stored in Infinity Code and synced into OpenCode's
 * `/root/.config/opencode/agents/<slug>.md` and `/root/.config/opencode/opencode.json` (`agents`).
 */
data class CustomAgentConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val slug: String = slugify(name),
    val description: String = "",
    val systemPrompt: String,
    val scopeMode: CustomAgentScopeMode = CustomAgentScopeMode.PRIMARY,
    val modelOverride: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    fun toOpenCodeJsonObject(): JSONObject = JSONObject().apply {
        put("description", description.ifBlank { "Custom agent: $name" })
        put("mode", scopeMode.id)
        if (modelOverride.isNotBlank()) {
            put("model", modelOverride.trim())
        }
        put("system", systemPrompt.trim())
    }

    /**
     * Generates an official OpenCode Markdown agent file (`.opencode/agents/<slug>.md` /
     * `/root/.config/opencode/agents/<slug>.md`) with YAML frontmatter and Markdown system prompt.
     */
    fun toOpenCodeMarkdown(): String = buildString {
        appendLine("---")
        appendLine("name: ${yamlScalar(slug)}")
        appendLine("description: ${yamlScalar(description.ifBlank { "Custom agent: $name" })}")
        appendLine("mode: ${scopeMode.id}")
        if (modelOverride.isNotBlank()) {
            appendLine("model: ${yamlScalar(modelOverride.trim())}")
        }
        appendLine("---")
        appendLine()
        append(systemPrompt.trim())
        appendLine()
    }

    companion object {
        private val NON_SLUG_CHARS = Regex("[^a-z0-9_-]+")
        private val MULTI_DASH = Regex("-{2,}")

        fun slugify(name: String): String {
            val cleaned = name.trim()
                .lowercase(Locale.US)
                .replace(NON_SLUG_CHARS, "-")
                .replace(MULTI_DASH, "-")
                .trim('-', '_')
                .take(48)
            return cleaned.ifBlank { "custom-agent" }
        }

        private fun yamlScalar(value: String): String {
            val singleLine = value.replace("\r", " ").replace("\n", " ").trim()
            val escaped = singleLine.replace("\\", "\\\\").replace("\"", "\\\"")
            return "\"$escaped\""
        }

        fun encodeListToJson(items: List<CustomAgentConfig>): String {
            val arr = JSONArray()
            items.forEach { agent ->
                arr.put(
                    JSONObject().apply {
                        put("id", agent.id)
                        put("name", agent.name)
                        put("slug", agent.slug)
                        put("description", agent.description)
                        put("systemPrompt", agent.systemPrompt)
                        put("scopeMode", agent.scopeMode.id)
                        put("modelOverride", agent.modelOverride)
                        put("updatedAtMs", agent.updatedAtMs)
                    }
                )
            }
            return arr.toString()
        }

        fun decodeListFromJson(raw: String): List<CustomAgentConfig> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val name = obj.optString("name", "").trim()
                        val prompt = obj.optString("systemPrompt", "").trim()
                        if (name.isEmpty() || prompt.isEmpty()) continue
                        val id = obj.optString("id", "").ifBlank { UUID.randomUUID().toString() }
                        val slug = obj.optString("slug", "").ifBlank { slugify(name) }
                        add(
                            CustomAgentConfig(
                                id = id,
                                name = name,
                                slug = slugify(slug),
                                description = obj.optString("description", "").trim(),
                                systemPrompt = prompt,
                                scopeMode = CustomAgentScopeMode.fromId(obj.optString("scopeMode", "primary")),
                                modelOverride = obj.optString("modelOverride", "").trim(),
                                updatedAtMs = obj.optLong("updatedAtMs", 0L),
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
