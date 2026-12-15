package com.infinitycode.mcp.local

import org.json.JSONObject

/** Schema of one MCP tool exposed by a local toolset. */
data class McpToolSchema(
    val name: String,
    val description: String,
    val inputSchema: JSONObject,
) {
    fun toMcpToolJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", inputSchema)
    }
}

/** Result of one MCP tool call. */
data class McpToolCallResult(
    val isError: Boolean,
    val contentText: String,
    val structuredJson: JSONObject? = null,
)
