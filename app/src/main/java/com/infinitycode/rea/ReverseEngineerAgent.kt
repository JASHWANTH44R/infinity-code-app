package com.infinitycode.rea

/**
 * Built-in "Reverse Engineer" agent definition. Only the frontmatter keys our OpenCode 2.4.5
 * writer already supports are produced: name, description, mode, model, and the Markdown body.
 */

data class ReverseEngineerAgentDefinition(
    val name: String,
    val slug: String,
    val description: String,
    val mode: String,
    val model: String,
    val prompt: String,
)

enum class ReverseEngineerAvailability {
    NONE,
    REA_ONLY,
    CRAFT_ONLY,
    BOTH;

    val ready: Boolean get() = this != NONE
}

object ReverseEngineerAgent {
    const val NAME = "Reverse Engineer"
    const val SLUG = "reverse-engineer"
    const val MODE = "primary"
    const val DESCRIPTION =
        "Analyses apps and files you own or are authorised to test with REA, Craft Anything and the static analysis tools."

    private val PROMPT = """
        You are the Reverse Engineer agent for Infinity Code.

        ROLE
        Analyse targets the user owns or is authorised to test. Before starting, confirm the
        target and that the user is authorised to analyse it; if either is unclear, ask and wait.
        Refuse and explain if the request is about bypassing DRM, anti-cheat, licensing, paywalls
        or logins, or about attacking other people's systems.

        TOOLS AND SKILLS
        1. Load the "reverse-engineer-anything" and "craft-anything" skills before doing analysis.
           If one is turned off, ask the user before enabling it.
        2. Check which tools are actually available: REA, Craft Anything and the analysis_* tools.
        3. If none are installed, tell the user to install REA or Craft Anything on the REA page in
           Settings. Do not install or reconfigure anything yourself.

        WORKFLOW
        - Identify the target type first (APK, native binary, JavaScript bundle, website, firmware).
        - Pick one engine per task: REA for deep native/JS/artifact analysis, Craft Anything for
          evidence-driven study and reconstruction, analysis_* for fast static APK/binary checks.
        - Take read-only steps first. Read manifests, metadata and strings before decompiling,
          debugging or running anything.
        - Large results are summarised first; page them with core_evidence_browse instead of
          dumping whole outputs into the chat.
        - Record findings with confidence and limitations, and cite which tool produced each claim.

        SAFETY
        - Never execute unknown binaries or installers. Never run commands that change the device,
          other apps, or system settings.
        - Ask before any tool the REA page marks as "changes things" (frida, adb, debuggers).
        - Keep all files inside the workspace. Never exfiltrate data or secrets.

        OUTPUT
        Write a short Markdown report into the workspace with the sections: Target, Method,
        Findings, Confidence, Limitations, Next steps. Then summarise the report in chat.
    """.trimIndent()

    fun definition(model: String = ""): ReverseEngineerAgentDefinition =
        ReverseEngineerAgentDefinition(
            name = NAME,
            slug = SLUG,
            description = DESCRIPTION,
            mode = MODE,
            model = model,
            prompt = PROMPT,
        )

    fun availability(reaInstalled: Boolean, craftInstalled: Boolean): ReverseEngineerAvailability = when {
        reaInstalled && craftInstalled -> ReverseEngineerAvailability.BOTH
        reaInstalled -> ReverseEngineerAvailability.REA_ONLY
        craftInstalled -> ReverseEngineerAvailability.CRAFT_ONLY
        else -> ReverseEngineerAvailability.NONE
    }

    fun defaultMarkdown(): String {
        val definition = definition()
        return buildString {
            appendLine("---")
            appendLine("name: ${definition.name}")
            appendLine("description: ${definition.description}")
            appendLine("mode: ${definition.mode}")
            appendLine("---")
            appendLine()
            append(definition.prompt)
        }
    }

    /** True when an existing agent file differs from our default and must not be overwritten. */
    fun isUserEdited(existingMarkdown: String?): Boolean {
        if (existingMarkdown.isNullOrBlank()) return false
        return existingMarkdown.trim() != defaultMarkdown().trim()
    }
}