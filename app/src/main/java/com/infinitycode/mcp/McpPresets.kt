package com.infinitycode.mcp

/**
 * What a preset needs to be added to OpenCode.
 */
enum class McpPresetKind { LOCAL_LOOPBACK, REMOTE, PLUGIN_PICKER, REA_PAGE, CUSTOM }

/**
 * Static description of one MCP preset; UI colours and icons are added by a later prompt.
 */
data class McpPresetSpec(
    val id: String,
    val serverName: String?,
    val kind: McpPresetKind,
    val path: String? = null,
    val remoteUrl: String? = null,
    val headerHint: String? = null,
)

/**
 * Built-in MCP presets in display order.
 */
object McpPresets {

    /** Returns every preset in the order the settings screen shows them. */
    fun all(): List<McpPresetSpec> = listOf(
        McpPresetSpec("plugin_developer", "plugin_developer_mcp", McpPresetKind.LOCAL_LOOPBACK, path = "/plugin_developer"),
        McpPresetSpec("browser", "browser_mcp", McpPresetKind.LOCAL_LOOPBACK, path = "/browser"),
        McpPresetSpec("terminal", "terminal_mcp", McpPresetKind.LOCAL_LOOPBACK, path = "/terminal"),
        McpPresetSpec("android", "android_automation_mcp", McpPresetKind.LOCAL_LOOPBACK, path = "/android"),
        McpPresetSpec("notes", "notes_mcp", McpPresetKind.LOCAL_LOOPBACK, path = "/notes"),
        McpPresetSpec("theme", "theme_mcp", McpPresetKind.LOCAL_LOOPBACK, path = "/theme"),
        McpPresetSpec("language", "language_mcp", McpPresetKind.LOCAL_LOOPBACK, path = "/language"),
        McpPresetSpec(
            "stitch",
            "stitch",
            McpPresetKind.REMOTE,
            remoteUrl = "https://stitch.googleapis.com/mcp",
            headerHint = "X-Goog-Api-Key: ",
        ),
        McpPresetSpec("rea", "rea_mcp", McpPresetKind.LOCAL_LOOPBACK, path = "/rea"),
        McpPresetSpec("rea_engine", "rea", McpPresetKind.REA_PAGE),
        McpPresetSpec("craft_anything", "craft-anything", McpPresetKind.REA_PAGE),
        McpPresetSpec("plugin", null, McpPresetKind.PLUGIN_PICKER),
        McpPresetSpec("custom", null, McpPresetKind.CUSTOM),
    )

    /** Returns true when the preset's server is already configured; pickers are never added. */
    fun isAdded(p: McpPresetSpec, servers: List<McpServer>): Boolean {
        if (p.kind == McpPresetKind.CUSTOM ||
            p.kind == McpPresetKind.PLUGIN_PICKER ||
            p.kind == McpPresetKind.REA_PAGE
        ) {
            return false
        }
        val name = p.serverName ?: return false
        return servers.any { it.name == name }
    }

    /** Builds a ready-to-edit draft for a preset; plugin pickers and unknown kinds return null. */
    fun draftFor(p: McpPresetSpec, port: Int, deviceKey: String): McpDraft? = when (p.kind) {
        McpPresetKind.LOCAL_LOOPBACK -> McpDraft(
            name = p.serverName.orEmpty(),
            remote = true,
            url = "http://127.0.0.1:$port${p.path.orEmpty()}",
            headers = if (deviceKey.isBlank()) "" else "X-Device-Id: $deviceKey",
        )
        McpPresetKind.REMOTE -> McpDraft(
            name = p.serverName.orEmpty(),
            remote = true,
            url = p.remoteUrl.orEmpty(),
            headers = p.headerHint.orEmpty(),
        )
        McpPresetKind.CUSTOM -> McpDraft()
        McpPresetKind.PLUGIN_PICKER -> null
        McpPresetKind.REA_PAGE -> null
    }
}
