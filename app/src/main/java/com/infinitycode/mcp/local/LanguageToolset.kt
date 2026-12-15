package com.infinitycode.mcp.local

import android.content.Context
import com.infinitycode.automation.AutomationToolCallResult
import com.infinitycode.automation.AutomationToolSchema
import org.json.JSONArray
import org.json.JSONObject

/**
 * Language preset: read-only inspection of the app's string resources.
 *
 * Infinity Code currently ships a single English resource set, so these tools list and search the
 * compiled `strings.xml` values instead of pretending to translate the running app.
 */
class LanguageToolset(context: Context) : LocalMcpToolset {

    private val appContext = context.applicationContext
    private val resources = appContext.resources

    override val path: String = "/language"
    override val serverName: String = "language_mcp"
    override val instructions: String =
        "Inspect the app's English string resources. Infinity Code has no translation layer yet, " +
            "so these tools are read-only."

    override fun tools(): List<AutomationToolSchema> = listOf(
        AutomationToolSchema(
            name = TOOL_LIST,
            description = "List the app's locales and the number of string resources.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_STRINGS,
            description = "Return all string resource keys and their English values.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_GET,
            description = "Return one string resource value by its key (for example app_name).",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("key" to McpSchemas.string("String resource key.")),
                required = listOf("key"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_FIND,
            description = "Find string resources whose key or value contains a query.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("query" to McpSchemas.string("Text to search for.")),
                required = listOf("query"),
            ),
        ),
    )

    override suspend fun execute(toolName: String, arguments: JSONObject): AutomationToolCallResult =
        when (toolName) {
            TOOL_LIST -> {
                val locales = resources.configuration.locales
                val localeArray = JSONArray()
                for (index in 0 until locales.size()) {
                    localeArray.put(locales.get(index).toLanguageTag())
                }
                mcpJson(
                    JSONObject()
                        .put("locales", localeArray)
                        .put("string_count", stringEntries().size)
                        .put("translated_locales", JSONArray(listOf("en"))),
                )
            }

            TOOL_STRINGS -> mcpJson(JSONObject().put("strings", stringsJson(stringEntries())))

            TOOL_GET -> {
                val key = arguments.optString("key", "").trim()
                if (key.isEmpty()) return mcpFail("Pass a string key.")
                val value = stringEntries().firstOrNull { it.first == key }
                    ?: return mcpFail("No string resource '$key'.")
                mcpJson(JSONObject().put("key", value.first).put("value", value.second))
            }

            TOOL_FIND -> {
                val query = arguments.optString("query", "").trim()
                if (query.isEmpty()) return mcpFail("Pass a query.")
                val matches = stringEntries().filter {
                    it.first.contains(query, ignoreCase = true) || it.second.contains(query, ignoreCase = true)
                }
                mcpJson(JSONObject().put("count", matches.size).put("strings", stringsJson(matches)))
            }

            else -> mcpFail("Unknown language tool '$toolName'.")
        }

    private fun stringsJson(entries: List<Pair<String, String>>): JSONObject {
        val obj = JSONObject()
        entries.forEach { (key, value) -> obj.put(key, value) }
        return obj
    }

    private fun stringEntries(): List<Pair<String, String>> {
        val clazz = runCatching { Class.forName("com.infinitycode.R\$string") }.getOrNull()
            ?: return emptyList()
        return clazz.fields
            .filter { it.type == Int::class.javaPrimitiveType }
            .mapNotNull { field ->
                val id = runCatching { field.getInt(null) }.getOrNull() ?: return@mapNotNull null
                val value = runCatching { resources.getString(id) }.getOrNull() ?: return@mapNotNull null
                field.name to value
            }
            .sortedBy { it.first }
    }

    private companion object {
        const val TOOL_LIST = "language_list"
        const val TOOL_STRINGS = "language_list_strings"
        const val TOOL_GET = "language_get_string"
        const val TOOL_FIND = "language_find"
    }
}