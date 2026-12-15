package com.infinitycode.rea

/**
 * Craft Anything has no toolset-selection flag in its MCP command (v0.7.0 exposes
 * `list_toolsets` / `enable_toolset` meta-tools instead). This parser exists so a future release
 * with an explicit flag is used automatically, and so the choice can be kept as advisory text
 * in the skill when there is none.
 */
object CraftToolsetArgs {

    private val TOOLSET_NAMES = setOf("--toolset", "--toolsets", "--tool", "--tools")

    /**
     * Finds an explicit toolset-selection option in `craft-anything-cli mcp --help` output.
     * Returns null when the command only has the meta-tool flow.
     */
    fun toolsetFlag(helpText: String): String? {
        helpText.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (!trimmed.startsWith("-")) return@forEach
            val candidate = trimmed.substringBefore(' ').substringBefore('=').lowercase()
            if (candidate in TOOLSET_NAMES || candidate.contains("toolset")) {
                return trimmed.substringBefore(' ').substringBefore('=')
            }
        }
        return null
    }

    /** Arguments for the cached help flag; empty when there is no flag or nothing selected. */
    fun arguments(flag: String?, toolsets: List<String>): List<String> {
        val cleaned = toolsets.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (flag.isNullOrBlank() || cleaned.isEmpty()) return emptyList()
        return listOf(flag, cleaned.joinToString(","))
    }

    /** Human-readable note written into the Craft Anything skill. */
    fun advisory(toolsets: List<String>): String {
        val cleaned = toolsets.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) {
            return "Start with the Essentials tools, then use `list_toolsets` and `enable_toolset` to add only the groups you need."
        }
        return "The person prefers these toolsets: ${cleaned.joinToString(", ")}. Start with the Essentials tools and " +
            "use `list_toolsets` / `enable_toolset` to add them; the MCP command has no toolset flag."
    }
}
