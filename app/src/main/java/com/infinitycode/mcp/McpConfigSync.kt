package com.infinitycode.mcp

import com.infinitycode.automation.AutomationMcpCatalog
import com.infinitycode.data.db.McpServerEntity
import com.infinitycode.data.db.McpTransport
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Mirrors the app's legacy MCP server database into OpenCode's config through
 * [OpenCodeMcpRepository], the only writer of the `mcp` block.
 */
object McpConfigSync {

    /**
     * Applies the database list to the config. Active servers are upserted, managed entries that
     * became inactive are disabled, and user-owned entries are never overwritten.
     */
    fun sync(
        repository: OpenCodeMcpRepository,
        servers: List<McpServerEntity>,
        builtinUrl: String,
        builtinBearerToken: String,
    ): Result<Unit> = runCatching {
        val listed = repository.listServers().getOrThrow().associateBy { it.name }
        val managed = repository.managedNames().getOrThrow()
        var firstFailure: Throwable? = null

        servers.forEach { server ->
            val name = configName(server)
            val existing = listed[name]
            if (existing != null && !existing.saved) return@forEach

            runCatching {
                if (isActive(server)) {
                    // upsert keeps `disabled` when the user turned this server off in the new screen.
                    repository.upsert(draftFor(server, builtinUrl, builtinBearerToken)).getOrThrow()
                } else if (existing != null && name in managed && existing.status != McpStatus.DISABLED) {
                    repository.setEnabled(name, false).getOrThrow()
                }
            }.onFailure { failure ->
                if (firstFailure == null) firstFailure = failure
            }
        }

        // One malformed database row must not stop the other servers from being synced.
        firstFailure?.let { throw it }
    }

    /** Removes one database server's managed entry; a user-owned entry is left untouched. */
    fun removeServer(repository: OpenCodeMcpRepository, server: McpServerEntity): Result<Unit> =
        runCatching {
            val name = configName(server)
            if (name in repository.managedNames().getOrThrow()) {
                repository.remove(name).getOrThrow()
            }
        }

    /** Applies an explicit toggle from the legacy MCP screen to a managed entry. */
    fun setEnabled(
        repository: OpenCodeMcpRepository,
        server: McpServerEntity,
        enabled: Boolean,
    ): Result<Unit> = runCatching {
        val name = configName(server)
        if (name in repository.managedNames().getOrThrow()) {
            repository.setEnabled(name, enabled).getOrThrow()
        }
    }

    /** Converts a database server into the draft shape the repository writes. */
    fun draftFor(
        server: McpServerEntity,
        builtinUrl: String,
        builtinBearerToken: String,
    ): McpDraft {
        val name = configName(server)
        return if (server.mcpTransport == McpTransport.STDIO) {
            McpDraft(
                name = name,
                remote = false,
                command = McpLogic.joinCommand(listOf(server.command.trim()) + parseArgs(server.argsJson)),
            )
        } else {
            val builtin = server.id == AutomationMcpCatalog.BUILTIN_SERVER_ID
            McpDraft(
                name = name,
                remote = true,
                url = if (builtin) builtinUrl else server.endpointUrl.trim(),
                headers = if (builtin && builtinBearerToken.isNotBlank()) {
                    "Authorization: Bearer $builtinBearerToken"
                } else {
                    ""
                },
            )
        }
    }

    /** Returns the OpenCode-safe key for a database server's name. */
    fun configName(server: McpServerEntity): String =
        server.name.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-')
            .take(64)
            .ifBlank { server.id }

    private fun isActive(server: McpServerEntity): Boolean {
        if (!server.enabled) return false
        val needsConsent = server.mcpTransport == McpTransport.STDIO ||
            server.id == AutomationMcpCatalog.BUILTIN_SERVER_ID
        return !needsConsent || server.userConsented
    }

    private fun parseArgs(raw: String): List<String> = runCatching {
        (Json.parseToJsonElement(raw) as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.filter { it.isNotEmpty() }
    }.getOrNull().orEmpty()
}
