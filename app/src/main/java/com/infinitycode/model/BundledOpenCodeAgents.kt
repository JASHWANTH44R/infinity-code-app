package com.infinitycode.model

import android.content.Context
import com.infinitycode.rea.ReverseEngineerAgent

/**
 * Bundled OpenCode custom agents and Markdown agent file parser.
 */
object BundledOpenCodeAgents {
    const val CODE_PRO_ID = "bundled-code-pro"
    const val CODE_PRO_NAME = "Code Pro"
    const val CODE_PRO_SLUG = "code-pro"
    const val CODE_PRO_ASSET_PATH = "agents/code-pro.md"
    const val CODE_PRO_DESCRIPTION = "Autonomous practitioner-grade coding & architecture agent"

    const val REVERSE_ENGINEER_ID = "bundled-reverse-engineer"

    /** Whether the bundled Reverse Engineer agent is absent, at its default, or user-edited. */
    enum class BundledAgentStatus { MISSING, DEFAULT, USER_EDITED }

    enum class BundledAgentDecision { CREATE, NOOP, REFUSE_USER_EDITED }

    /**
     * Compares the stored agent with the bundled default. A user-edited agent is never overwritten
     * unless the person explicitly asks to reset it.
     */
    fun reverseEngineerStatus(existing: CustomAgentConfig?): BundledAgentStatus {
        if (existing == null) return BundledAgentStatus.MISSING
        val default = reverseEngineerAgent()
        val same = existing.name == default.name &&
            existing.description == default.description &&
            existing.systemPrompt.trim() == default.systemPrompt.trim() &&
            existing.scopeMode == default.scopeMode &&
            existing.modelOverride.trim() == default.modelOverride.trim()
        return if (same) BundledAgentStatus.DEFAULT else BundledAgentStatus.USER_EDITED
    }

    fun decideReverseEngineer(existing: CustomAgentConfig?, reset: Boolean): BundledAgentDecision = when {
        existing == null -> BundledAgentDecision.CREATE
        reset -> BundledAgentDecision.CREATE
        reverseEngineerStatus(existing) == BundledAgentStatus.DEFAULT -> BundledAgentDecision.NOOP
        else -> BundledAgentDecision.REFUSE_USER_EDITED
    }

    /**
     * Built-in Reverse Engineer agent. Only the frontmatter fields our OpenCode 2.4.5 writer
     * supports are used (name, description, mode, model + body); per-agent skill/MCP limits are
     * not verified on 2.4.5, so its rules live in the system prompt.
     */
    fun reverseEngineerAgent(): CustomAgentConfig = CustomAgentConfig(
        id = REVERSE_ENGINEER_ID,
        name = ReverseEngineerAgent.NAME,
        slug = ReverseEngineerAgent.SLUG,
        description = ReverseEngineerAgent.DESCRIPTION,
        systemPrompt = ReverseEngineerAgent.definition().prompt,
        scopeMode = CustomAgentScopeMode.PRIMARY,
        modelOverride = "",
    )

    fun loadCodeProAgent(context: Context): CustomAgentConfig? {
        val raw = runCatching {
            context.assets.open(CODE_PRO_ASSET_PATH).bufferedReader().use { it.readText() }
        }.getOrNull()?.trim().orEmpty()
        if (raw.isBlank()) return null
        return CustomAgentConfig(
            id = CODE_PRO_ID,
            name = CODE_PRO_NAME,
            slug = CODE_PRO_SLUG,
            description = CODE_PRO_DESCRIPTION,
            systemPrompt = raw,
            scopeMode = CustomAgentScopeMode.PRIMARY,
            modelOverride = "",
        )
    }

    /**
     * Parses an OpenCode agent Markdown file (`*.md`), supporting either YAML frontmatter
     * (`---\nname: ...\ndescription: ...\nmode: ...\nmodel: ...\n---`) or plain Markdown
     * specs such as `CODE PRO.md`.
     */
    fun parseOpenCodeAgentMarkdown(
        rawMarkdown: String,
        fallbackName: String = "Custom Agent",
    ): CustomAgentConfig? {
        val normalized = rawMarkdown.replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) return null

        var frontmatterName = ""
        var frontmatterDesc = ""
        var frontmatterMode = CustomAgentScopeMode.PRIMARY
        var frontmatterModel = ""
        var promptBody = normalized

        if (normalized.startsWith("---\n")) {
            val closingIdx = normalized.indexOf("\n---", startIndex = 4)
            if (closingIdx > 0) {
                val yamlBlock = normalized.substring(4, closingIdx)
                yamlBlock.lineSequence().forEach { line ->
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val key = line.substring(0, colon).trim().lowercase()
                        val value = unquoteYaml(line.substring(colon + 1).trim())
                        when (key) {
                            "name" -> if (value.isNotEmpty()) frontmatterName = value
                            "description" -> if (value.isNotEmpty()) frontmatterDesc = value
                            "mode" -> frontmatterMode = CustomAgentScopeMode.fromId(value)
                            "model" -> if (value.isNotEmpty()) frontmatterModel = value
                        }
                    }
                }
                val afterFence = normalized.indexOf('\n', startIndex = closingIdx + 4)
                promptBody = if (afterFence >= 0) normalized.substring(afterFence + 1).trim() else ""
            }
        }

        if (promptBody.isEmpty()) return null

        val cleanFallback = fallbackName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .removeSuffix(".md")
            .removeSuffix(".markdown")
            .replace('_', ' ')
            .trim()
            .ifBlank { "Imported Agent" }

        val headingTitle = promptBody.lineSequence()
            .firstOrNull { it.trimStart().startsWith("# ") }
            ?.trimStart()
            ?.removePrefix("# ")
            ?.trim()
            .orEmpty()

        val resolvedName = frontmatterName.ifBlank {
            if (cleanFallback.isNotBlank() && cleanFallback != "Imported Agent") cleanFallback else headingTitle
        }.ifBlank { "Imported Agent" }

        val resolvedDesc = frontmatterDesc.ifBlank {
            promptBody.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("```") }
                ?.take(140)
                .orEmpty()
        }

        return CustomAgentConfig(
            name = resolvedName,
            slug = CustomAgentConfig.slugify(resolvedName),
            description = resolvedDesc,
            systemPrompt = promptBody,
            scopeMode = frontmatterMode,
            modelOverride = frontmatterModel,
        )
    }

    private fun unquoteYaml(value: String): String {
        if (value.length >= 2) {
            if ((value.startsWith('"') && value.endsWith('"')) ||
                (value.startsWith('\'') && value.endsWith('\''))
            ) {
                return value.substring(1, value.length - 1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
                    .trim()
            }
        }
        return value.trim()
    }
}
