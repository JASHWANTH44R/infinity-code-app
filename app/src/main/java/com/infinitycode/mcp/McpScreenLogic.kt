package com.infinitycode.mcp

import com.infinitycode.rea.ReaMcpReconciler
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Preset ids this screen currently exposes. The plugin picker and the Android automation server are
 * hidden: automation (plus the REA analysis tools) is already provided by the old DB-backed MCP
 * Manager on the first loopback server, and the plugin picker needs a plugin runtime that Infinity
 * Code does not have yet.
 *
 * The remaining local presets are served by the second loopback server (`LocalMcpHttpServer` on
 * port 4098): Browser, Terminal, Notes, Theme, Language, Plugin developer and REA.
 */
val availablePresetIds: Set<String> = setOf(
    "plugin_developer",
    "browser",
    "terminal",
    "notes",
    "theme",
    "language",
    "stitch",
    "rea",
    "rea_engine",
    "craft_anything",
    "custom",
)

/** The two MCP entries written and reconciled by the REA page. */
val reaManagedServerNames: Set<String> = setOf("rea", "craft-anything")

/** Tile state for the REA / Craft Anything navigation tiles. */
enum class ReaPresetTileState { SETUP, ENABLED, DISABLED, USER_EDITED }

/** Snapshot of the REA install state used by the MCP screen; supplied by preferences. */
data class ReaPresetSnapshot(
    val installedComponents: Set<String> = emptySet(),
    val fingerprints: Map<String, String> = emptyMap(),
)

/** One quick-preset tile and whether its server is already present. */
data class McpPresetTile(
    val spec: McpPresetSpec,
    val added: Boolean,
    val reaState: ReaPresetTileState? = null,
)

/**
 * One server row. DB-owned names always win over the repository's managed flag because the
 * MCP Manager sync rewrites those entries on every launch.
 */
data class McpServerRow(
    val server: McpServer,
    val canEdit: Boolean,
    val canDelete: Boolean,
    val dbManaged: Boolean,
    val reaManaged: Boolean = false,
) {
    val status: McpStatus get() = server.status
    val showConfigSuffix: Boolean get() = !server.saved
}

/** Pure state of the add/edit dialog. */
data class McpDialogState(
    val draft: McpDraft,
    val saving: Boolean = false,
    val errorDetail: String? = null,
) {
    val editing: Boolean get() = !draft.isNew
    val nameLocked: Boolean get() = editing
    val nameInvalid: Boolean get() = draft.name.isNotBlank() && !McpLogic.isValidName(draft.name)
    val canSave: Boolean get() = !saving && McpLogic.isValidDraft(draft)
}

/** Everything the MCP servers page renders. */
data class McpScreenState(
    val loading: Boolean = true,
    val servers: List<McpServer> = emptyList(),
    val dbServerNames: Set<String> = emptySet(),
    val reaInstalled: Set<String> = emptySet(),
    val reaMcpFingerprints: Map<String, String> = emptyMap(),
    val loadError: String? = null,
    val busyToggleName: String? = null,
    val dialog: McpDialogState? = null,
    val pendingRemoveName: String? = null,
) {
    val serverCount: Int get() = servers.size
    val hubCount: Int? get() = if (loading) null else servers.size
    val rows: List<McpServerRow> get() = McpScreenLogic.rows(servers, dbServerNames)
    val presets: List<McpPresetTile>
        get() = McpScreenLogic.presetTiles(servers, reaInstalled, reaMcpFingerprints)
}

/** One-shot messages rendered through string resources by the Compose layer. */
sealed interface McpScreenMessage {
    data class Saved(val name: String) : McpScreenMessage
    data class SaveFailed(val detail: String) : McpScreenMessage
    data class Enabled(val name: String) : McpScreenMessage
    data class Disabled(val name: String) : McpScreenMessage
    data class ToggleFailed(val name: String, val detail: String) : McpScreenMessage
    data class Removed(val name: String) : McpScreenMessage
    data class RemoveFailed(val detail: String) : McpScreenMessage
}

/** Colour family for a status line; the Compose layer maps it to theme colours. */
enum class McpStatusTone { ACCENT, ERROR, MUTED, WARNING }

/**
 * Small blocking facade over [OpenCodeMcpRepository] so the ViewModel can be tested with a fake.
 * Implementations run the repository calls off the main thread through the ViewModel dispatcher.
 */
interface McpServerStore {
    suspend fun list(): Result<List<McpServer>>
    suspend fun upsert(draft: McpDraft): Result<Unit>
    suspend fun setEnabled(name: String, enabled: Boolean): Result<Unit>
    suspend fun remove(name: String): Result<Unit>
}

/** Decisions shared by the screen and the ViewModel; pure Kotlin with no Android imports. */
object McpScreenLogic {

    fun rows(servers: List<McpServer>, dbServerNames: Set<String>): List<McpServerRow> =
        servers.map { server -> rowFor(server, dbServerNames) }

    fun rowFor(server: McpServer, dbServerNames: Set<String>): McpServerRow {
        val dbManaged = server.name in dbServerNames
        val reaManaged = server.name in reaManagedServerNames
        val editable = server.saved && !dbManaged && !reaManaged
        return McpServerRow(
            server = server,
            canEdit = editable,
            canDelete = editable,
            dbManaged = dbManaged,
            reaManaged = reaManaged,
        )
    }

    /** Returns the visible presets in display order, always with Custom last. */
    fun presetTiles(
        servers: List<McpServer>,
        reaInstalled: Set<String> = emptySet(),
        reaFingerprints: Map<String, String> = emptyMap(),
    ): List<McpPresetTile> {
        val available = McpPresets.all().filter { it.id in availablePresetIds }
        val ordered = available.filter { it.kind != McpPresetKind.CUSTOM } +
            available.filter { it.kind == McpPresetKind.CUSTOM }
        return ordered.map { spec ->
            McpPresetTile(
                spec = spec,
                added = McpPresets.isAdded(spec, servers),
                reaState = reaPresetState(spec.id, servers, reaInstalled, reaFingerprints),
            )
        }
    }

    /** State of a navigation tile; null for presets that are not owned by the REA page. */
    fun reaPresetState(
        presetId: String,
        servers: List<McpServer>,
        installedComponents: Set<String>,
        fingerprints: Map<String, String>,
    ): ReaPresetTileState? {
        val component = when (presetId) {
            "rea_engine" -> "rea"
            "craft_anything" -> "craft"
            else -> return null
        }
        if (component !in installedComponents) return ReaPresetTileState.SETUP
        val serverName = if (component == "rea") "rea" else "craft-anything"
        val server = servers.firstOrNull { it.name == serverName }
            ?: return ReaPresetTileState.DISABLED
        if (!server.saved) return ReaPresetTileState.USER_EDITED
        val stored = fingerprints[serverName]
        val current = ReaMcpReconciler.fingerprintOfConfig(server.config)
        if (!stored.isNullOrBlank() && stored != current) return ReaPresetTileState.USER_EDITED
        return if (server.status == McpStatus.DISABLED) {
            ReaPresetTileState.DISABLED
        } else {
            ReaPresetTileState.ENABLED
        }
    }

    /** URL for a remote server or the joined command for a local one; empty when unknown. */
    fun targetOf(config: JsonObject?): String {
        if (config == null) return ""
        val type = (config["type"] as? JsonPrimitive)?.contentOrNull
        return if (type == "local") {
            (config["command"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.joinToString(" ")
                .orEmpty()
        } else {
            (config["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        }
    }

    fun toneOf(status: McpStatus): McpStatusTone = when (status) {
        McpStatus.CONNECTED -> McpStatusTone.ACCENT
        McpStatus.FAILED -> McpStatusTone.ERROR
        McpStatus.NEEDS_AUTH, McpStatus.PENDING -> McpStatusTone.WARNING
        McpStatus.DISABLED, McpStatus.NOT_STARTED, McpStatus.OTHER -> McpStatusTone.MUTED
    }

    fun dialogForAdd(): McpDialogState = McpDialogState(draft = McpDraft())

    /** Builds the prefilled dialog for a preset, or null when the preset is only a picker. */
    fun dialogForPreset(spec: McpPresetSpec, port: Int = 0, deviceKey: String = ""): McpDialogState? {
        val draft = McpPresets.draftFor(spec, port, deviceKey) ?: return null
        return McpDialogState(draft = draft.copy(isNew = true))
    }

    /** Builds the locked-name edit dialog for an app-managed server, or null. */
    fun dialogForEdit(server: McpServer): McpDialogState? {
        if (!server.saved) return null
        val draft = server.config
            ?.let { McpLogic.draftFromConfig(server.name, it) }
            ?: McpDraft(name = server.name, isNew = false)
        return McpDialogState(draft = draft.copy(isNew = false))
    }

    /** Keeps everything typed in both transports and only switches the selected chip. */
    fun withTransport(dialog: McpDialogState, remote: Boolean): McpDialogState =
        dialog.copy(draft = dialog.draft.copy(remote = remote), errorDetail = null)

    /** Replaces header and environment values from [draft] before a failure is shown anywhere. */
    fun sanitizeFailure(message: String?, draft: McpDraft?): String {
        val text = message?.takeIf { it.isNotBlank() } ?: "Unknown error"
        if (draft == null) return text
        val secrets = LinkedHashSet<String>()
        McpLogic.parsePairs(draft.headers, ':').values.filterTo(secrets) { it.isNotBlank() }
        McpLogic.parsePairs(draft.env, '=').values.filterTo(secrets) { it.isNotBlank() }
        var redacted = text
        secrets.sortedByDescending { it.length }.forEach { secret ->
            redacted = redacted.replace(secret, "***")
        }
        return redacted
    }
}
