package com.infinitycode.mcp.local

import android.content.Context
import com.infinitycode.automation.AutomationToolCallResult
import com.infinitycode.automation.AutomationToolSchema
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.model.AppThemeMode
import org.json.JSONArray
import org.json.JSONObject

/**
 * Theme preset: reads and switches Infinity Code's light/dark/system theme. Changes are written to
 * the same DataStore the Settings screen uses, so the running app updates immediately.
 */
class ThemeToolset(context: Context) : LocalMcpToolset {

    private val prefsRepo = InstallPreferencesRepository(context.applicationContext)

    override val path: String = "/theme"
    override val serverName: String = "theme_mcp"
    override val instructions: String =
        "Read or switch the app's appearance. Use theme_set_mode to change light/dark/system; " +
            "the change applies to every screen immediately."

    override fun tools(): List<AutomationToolSchema> = listOf(
        AutomationToolSchema(
            name = TOOL_LIST,
            description = "List the available app theme modes.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_GET,
            description = "Return the current app theme mode.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_SET_MODE,
            description = "Switch the app theme. mode is one of system, light, dark.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "mode" to McpSchemas.string(
                        "Theme mode to apply.",
                        enum = AppThemeMode.entries.map { it.id },
                    ),
                ),
                required = listOf("mode"),
            ),
        ),
    )

    override suspend fun execute(toolName: String, arguments: JSONObject): AutomationToolCallResult =
        when (toolName) {
            TOOL_LIST -> mcpJson(
                JSONObject().put(
                    "modes",
                    JSONArray(
                        AppThemeMode.entries.map { mode ->
                            JSONObject().put("id", mode.id).put("label", mode.label)
                        },
                    ),
                ),
            )

            TOOL_GET -> mcpJson(currentThemeJson())

            TOOL_SET_MODE -> {
                val requested = arguments.optString("mode", "").trim()
                val mode = AppThemeMode.entries.firstOrNull { it.id.equals(requested, ignoreCase = true) }
                    ?: return mcpFail("Unknown theme mode '$requested'. Use system, light or dark.")
                prefsRepo.setThemeMode(mode)
                mcpJson(
                    currentThemeJson().apply {
                        put("applied", true)
                    },
                )
            }

            else -> mcpFail("Unknown theme tool '$toolName'.")
        }

    private suspend fun currentThemeJson(): JSONObject {
        val mode = prefsRepo.getSnapshot().themeMode
        return JSONObject().put("mode", mode.id).put("label", mode.label)
    }

    private companion object {
        const val TOOL_LIST = "theme_list"
        const val TOOL_GET = "theme_get"
        const val TOOL_SET_MODE = "theme_set_mode"
    }
}