package com.infinitycode.mcp.local

import android.content.Context
import com.infinitycode.automation.AutomationToolCallResult
import com.infinitycode.automation.AutomationToolSchema
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.engine.ManifestValidationResult
import com.infinitycode.engine.PluginManagerEngine
import org.json.JSONArray
import org.json.JSONObject

/**
 * Plugin developer preset: read-only helpers for working with OpenCode plugin manifests.
 *
 * Installing a plugin still requires the user to approve its permissions in the Plugin Manager, so
 * this tool set deliberately exposes only listing and validation.
 */
class PluginToolset(context: Context) : LocalMcpToolset {

    private val db = InfinityDatabase.getInstance(context.applicationContext)
    private val engine = PluginManagerEngine()

    override val path: String = "/plugin_developer"
    override val serverName: String = "plugin_developer_mcp"
    override val instructions: String =
        "Inspect installed plugins and validate plugin manifests before the user installs them. " +
            "Installation itself stays in the Plugin Manager screen where permissions are approved."

    override fun tools(): List<AutomationToolSchema> = listOf(
        AutomationToolSchema(
            name = TOOL_LIST,
            description = "List the plugins currently installed in Infinity Code.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_VALIDATE,
            description = "Validate a plugin manifest from raw JSON or a URL. Returns the parsed manifest or the reason it is invalid.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "manifest_json" to McpSchemas.string("Raw manifest JSON to validate."),
                    "url" to McpSchemas.string("URL of a manifest or catalog JSON to fetch and validate."),
                ),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_TRUST,
            description = "Return Infinity Code's plugin trust-boundary disclosure.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
    )

    override suspend fun execute(toolName: String, arguments: JSONObject): AutomationToolCallResult =
        when (toolName) {
            TOOL_LIST -> listInstalled()
            TOOL_VALIDATE -> validate(arguments)
            TOOL_TRUST -> mcpOk(PluginManagerEngine.TRUST_BOUNDARY_DISCLOSURE)
            else -> mcpFail("Unknown plugin tool '$toolName'.")
        }

    private suspend fun listInstalled(): AutomationToolCallResult {
        val plugins = db.pluginDao().getAll()
        val array = JSONArray()
        plugins.forEach { plugin ->
            array.put(
                JSONObject()
                    .put("id", plugin.id)
                    .put("name", plugin.name)
                    .put("publisher", plugin.publisher)
                    .put("version", plugin.version)
                    .put("enabled", plugin.enabled)
                    .put("permissions", JSONArray(PluginManagerEngine.parseStringList(plugin.permissionsJson))),
            )
        }
        return mcpJson(JSONObject().put("count", plugins.size).put("plugins", array))
    }

    private suspend fun validate(arguments: JSONObject): AutomationToolCallResult {
        val rawJson = arguments.optString("manifest_json", "").trim()
        if (rawJson.isNotEmpty()) {
            return when (val result = PluginManagerEngine.validateManifestJson(rawJson)) {
                is ManifestValidationResult.Valid -> mcpJson(manifestJson(result.manifest))
                is ManifestValidationResult.Invalid -> mcpFail("Invalid manifest: ${result.reason}")
            }
        }

        val url = arguments.optString("url", "").trim()
        if (url.isEmpty()) return mcpFail("Pass manifest_json or url.")
        return runCatching { engine.fetchCatalogOrManifest(url) }
            .fold(
                onSuccess = { (manifests, errors) ->
                    val array = JSONArray()
                    manifests.forEach { array.put(manifestJson(it)) }
                    mcpJson(
                        JSONObject()
                            .put("valid_manifests", array)
                            .put("errors", JSONArray(errors)),
                    )
                },
                onFailure = { mcpFail("Could not fetch or validate: ${it.message ?: it.javaClass.simpleName}") },
            )
    }

    private fun manifestJson(manifest: com.infinitycode.engine.PluginManifest): JSONObject = JSONObject()
        .put("id", manifest.id)
        .put("name", manifest.name)
        .put("publisher", manifest.publisher)
        .put("version", manifest.version)
        .put("description", manifest.description)
        .put("compatibility", manifest.compatibility)
        .put("entryPoint", manifest.entryPoint)
        .put("sha256", manifest.sha256)
        .put("downloadUrl", manifest.downloadUrl)
        .put("permissions", JSONArray(manifest.requestedPermissions))

    private companion object {
        const val TOOL_LIST = "plugin_list"
        const val TOOL_VALIDATE = "plugin_validate_manifest"
        const val TOOL_TRUST = "plugin_trust_boundary"
    }
}