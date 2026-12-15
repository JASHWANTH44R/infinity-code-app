package com.infinitycode.mcp.local

import com.infinitycode.automation.AutomationToolCallResult
import com.infinitycode.automation.AutomationToolSchema
import org.json.JSONObject

/**
 * Bridge between the REA preset and the (optional) Android Analysis Tools feature.
 *
 * The analysis package is developed separately; this bridge keeps the committed MCP preset server
 * free of that dependency. Until the analysis feature registers itself, the REA toolset reports
 * that the tools are unavailable instead of failing to compile or crashing.
 */
object ReaRuntimeBridge {
    @Volatile
    var tools: List<AutomationToolSchema> = emptyList()

    @Volatile
    var executor: (suspend (String, JSONObject) -> AutomationToolCallResult)? = null
}

/**
 * REA preset: exposes the static APK/binary analysis tools on their own `/rea` MCP endpoint via
 * [ReaRuntimeBridge]. The tools are read-only and never execute, install or modify the file.
 */
class ReaToolset : LocalMcpToolset {
    override val path: String = "/rea"
    override val serverName: String = "rea_mcp"
    override val instructions: String =
        "Static APK and native-library analysis. Only analyze apps and files you own or are " +
            "authorized to analyze. Start with analysis_read_manifest, then decompile or inspect symbols."

    override fun tools(): List<AutomationToolSchema> = ReaRuntimeBridge.tools

    override suspend fun execute(toolName: String, arguments: JSONObject): AutomationToolCallResult {
        if (ReaRuntimeBridge.tools.none { it.name == toolName }) {
            return mcpFail("Unknown analysis tool '$toolName'.")
        }
        val executor = ReaRuntimeBridge.executor
            ?: return mcpFail(
                "Android Analysis Tools are not configured in this app session.",
            )
        return executor(toolName, arguments)
    }
}
