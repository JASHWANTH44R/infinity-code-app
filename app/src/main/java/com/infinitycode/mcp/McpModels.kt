package com.infinitycode.mcp

import kotlinx.serialization.json.JsonObject

/**
 * Editable form state for adding or editing one MCP server.
 */
data class McpDraft(
    val name: String = "",
    val remote: Boolean = true,
    val url: String = "",
    val headers: String = "",
    val command: String = "",
    val env: String = "",
    val isNew: Boolean = true,
)

/**
 * Connection state shown for one MCP server.
 */
enum class McpStatus { CONNECTED, FAILED, DISABLED, NEEDS_AUTH, PENDING, NOT_STARTED, OTHER }

/**
 * One MCP server as shown in the settings list.
 */
data class McpServer(
    val name: String,
    val saved: Boolean,
    val config: JsonObject?,
    val statusRaw: String?,
    val error: String?,
) {
    /** Parsed connection status. */
    val status: McpStatus get() = McpLogic.statusOf(statusRaw)
}
