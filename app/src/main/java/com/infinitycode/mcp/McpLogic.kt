package com.infinitycode.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Pure-Kotlin model and text helpers for the OpenCode MCP servers settings feature.
 */
object McpLogic {

    private val NAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")

    /** Parses "key<sep>value" lines, trims them, and keeps the last value for duplicate keys. */
    fun parsePairs(text: String, sep: Char): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            val index = line.indexOf(sep)
            if (index < 0) return@forEach
            val key = line.substring(0, index).trim()
            val value = line.substring(index + 1).trim()
            result[key] = value
        }
        return result
    }

    /**
     * Splits a shell-like command line, honouring single and double quotes; an unbalanced quote
     * consumes the rest of the input as one word (the quote character is removed, no exception).
     */
    fun splitCommand(text: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var started = false
        for (char in text) {
            if (quote != null) {
                if (char == quote) {
                    quote = null
                } else {
                    current.append(char)
                }
            } else {
                when {
                    char == '\'' || char == '"' -> {
                        quote = char
                        started = true
                    }
                    char.isWhitespace() -> {
                        if (started) {
                            parts += current.toString()
                            current.clear()
                            started = false
                        }
                    }
                    else -> {
                        current.append(char)
                        started = true
                    }
                }
            }
        }
        if (started) parts += current.toString()
        return parts
    }

    /** Joins command parts, wrapping any part that contains a space in double quotes. */
    fun joinCommand(parts: List<String>): String =
        parts.joinToString(" ") { part -> if (part.contains(' ')) "\"$part\"" else part }

    /** Renders a map as "key<sep>value" lines, preserving iteration order. */
    fun pairsToLines(map: Map<String, String>, sep: String): String =
        map.entries.joinToString("\n") { (key, value) -> "$key$sep$value" }

    /** Returns true when the trimmed name matches the allowed server-name pattern. */
    fun isValidName(name: String): Boolean = NAME_REGEX.matches(name.trim())

    /** Returns true when the draft's name, transport type and target are all usable. */
    fun isValidDraft(d: McpDraft): Boolean {
        if (!isValidName(d.name)) return false
        return if (d.remote) {
            val url = d.url.trim()
            url.startsWith("http://") || url.startsWith("https://")
        } else {
            splitCommand(d.command).isNotEmpty()
        }
    }

    /** Maps an OpenCode status string to the UI status enum. */
    fun statusOf(raw: String?): McpStatus = when (raw?.trim()?.lowercase()) {
        null -> McpStatus.NOT_STARTED
        "connected" -> McpStatus.CONNECTED
        "failed" -> McpStatus.FAILED
        "disabled" -> McpStatus.DISABLED
        "needs_auth", "needs_client_registration" -> McpStatus.NEEDS_AUTH
        "pending" -> McpStatus.PENDING
        else -> McpStatus.OTHER
    }

    /** Serialises a draft to the OpenCode config shape, omitting empty headers/environment. */
    fun toConfigJson(d: McpDraft): JsonObject {
        return if (d.remote) {
            val headers = parsePairs(d.headers, ':')
            buildJsonObject {
                put("type", "remote")
                put("url", d.url.trim())
                if (headers.isNotEmpty()) {
                    putJsonObject("headers") {
                        headers.forEach { (key, value) -> put(key, value) }
                    }
                }
            }
        } else {
            val environment = parsePairs(d.env, '=')
            buildJsonObject {
                put("type", "local")
                putJsonArray("command") {
                    splitCommand(d.command).forEach { part -> add(JsonPrimitive(part)) }
                }
                if (environment.isNotEmpty()) {
                    putJsonObject("environment") {
                        environment.forEach { (key, value) -> put(key, value) }
                    }
                }
            }
        }
    }

    /** Rebuilds a draft from a saved config object; missing or malformed fields become empty. */
    fun draftFromConfig(name: String, config: JsonObject): McpDraft {
        val type = (config["type"] as? JsonPrimitive)?.contentOrNull
        return if (type == "local") {
            val command = (config["command"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?: emptyList()
            val environment = (config["environment"] as? JsonObject)
                ?.mapNotNull { (key, value) ->
                    (value as? JsonPrimitive)?.contentOrNull?.let { key to it }
                }
                ?: emptyList()
            McpDraft(
                name = name,
                remote = false,
                command = joinCommand(command),
                env = pairsToLines(environment.toMap(), "="),
                isNew = false,
            )
        } else {
            val url = (config["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val headers = (config["headers"] as? JsonObject)
                ?.mapNotNull { (key, value) ->
                    (value as? JsonPrimitive)?.contentOrNull?.let { key to it }
                }
                ?: emptyList()
            McpDraft(
                name = name,
                remote = true,
                url = url,
                headers = pairsToLines(headers.toMap(), ": "),
                isNew = false,
            )
        }
    }

    /** Merges saved, live and locally-disabled servers into one alphabetically sorted list. */
    fun mergeServers(
        saved: Map<String, JsonObject>,
        live: Map<String, Pair<String?, String?>>,
        off: Set<String>,
    ): List<McpServer> {
        val names = sortedSetOf<String>()
        names += saved.keys
        names += live.keys
        names += off
        return names.filter { it.isNotBlank() }.map { name ->
            val disabled = name in off
            val liveEntry = live[name]
            McpServer(
                name = name,
                saved = name in saved,
                config = saved[name],
                statusRaw = if (disabled) "disabled" else liveEntry?.first,
                error = if (disabled) null else liveEntry?.second,
            )
        }
    }
}
