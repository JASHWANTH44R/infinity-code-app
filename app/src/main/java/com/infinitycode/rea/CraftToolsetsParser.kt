package com.infinitycode.rea

/**
 * Parses `craft-anything-cli commands` output into toolset names.
 * The exact format is read at runtime after installation; this parser is deliberately tolerant and
 * is marked UNVERIFIED until a real output is captured on device.
 */
object CraftToolsetsParser {
    private val headerPatterns = listOf(
        Regex("^toolset\\s*[:=]\\s*(.+)$", RegexOption.IGNORE_CASE),
        Regex("^##\\s+(.+)$"),
        Regex("^#{1,3}\\s+toolset\\s*[:=]?\\s*(.+)$", RegexOption.IGNORE_CASE),
        Regex("^\\[?([A-Za-z0-9 _-]+)]?\\s*\\((?:toolset|tools)\\)\\s*:?$", RegexOption.IGNORE_CASE),
    )
    private val colonHeader = Regex("^([A-Za-z0-9 _-]{2,40}):\\s*$")

    fun parse(output: String): List<String> {
        val found = linkedSetOf<String>()
        output.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("-") || line.startsWith("*")) return@forEach
            val match = headerPatterns.firstNotNullOfOrNull { it.find(line) }
                ?: colonHeader.find(line)
            val name = match?.groupValues?.get(1)?.trim()?.trim(':', '[', ']')?.trim()
            if (!name.isNullOrBlank() && name.length <= 40) {
                found += name.lowercase().replace(' ', '-')
            }
        }
        return found.toList()
    }
}