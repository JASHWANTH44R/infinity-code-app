package com.infinitycode.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

enum class ProviderType(
    val id: String,
    val displayName: String,
    val openCodeProviderId: String,
    val defaultBaseUrl: String,
    val defaultModelId: String,
    val requiresBaseUrl: Boolean,
    val requiresApiKey: Boolean,
    val keyPlaceholder: String,
) {
    OPENAI(
        id = "openai",
        displayName = "OpenAI",
        openCodeProviderId = "openai",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModelId = "gpt-4.1",
        requiresBaseUrl = false,
        requiresApiKey = true,
        keyPlaceholder = "sk-...",
    ),
    ANTHROPIC(
        id = "anthropic",
        displayName = "Anthropic",
        openCodeProviderId = "anthropic",
        defaultBaseUrl = "https://api.anthropic.com/v1",
        defaultModelId = "claude-sonnet-4-5",
        requiresBaseUrl = false,
        requiresApiKey = true,
        keyPlaceholder = "sk-ant-...",
    ),
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini",
        openCodeProviderId = "google",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModelId = "gemini-2.5-pro",
        requiresBaseUrl = false,
        requiresApiKey = true,
        keyPlaceholder = "AIza...",
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter",
        openCodeProviderId = "openrouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModelId = "anthropic/claude-sonnet-4",
        requiresBaseUrl = false,
        requiresApiKey = true,
        keyPlaceholder = "sk-or-v1-...",
    ),
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek",
        openCodeProviderId = "deepseek",
        defaultBaseUrl = "https://api.deepseek.com/v1",
        defaultModelId = "deepseek-chat",
        requiresBaseUrl = false,
        requiresApiKey = true,
        keyPlaceholder = "sk-...",
    ),
    OLLAMA_LOCAL(
        id = "ollama",
        displayName = "Ollama / Local",
        openCodeProviderId = "ollama",
        defaultBaseUrl = "http://127.0.0.1:11434/v1",
        defaultModelId = "",
        requiresBaseUrl = true,
        requiresApiKey = false,
        keyPlaceholder = "Optional bearer token (leave blank for local)",
    ),
    OPENAI_RESPONSES(
        id = "openai-responses",
        displayName = "OpenAI Responses",
        openCodeProviderId = "custom-openai-responses",
        defaultBaseUrl = "",
        defaultModelId = "",
        requiresBaseUrl = true,
        requiresApiKey = false,
        keyPlaceholder = "API key (optional for local endpoints)",
    ),
    ANTHROPIC_COMPATIBLE(
        id = "anthropic-compatible",
        displayName = "Anthropic-compatible",
        openCodeProviderId = "custom-anthropic",
        defaultBaseUrl = "",
        defaultModelId = "",
        requiresBaseUrl = true,
        requiresApiKey = false,
        keyPlaceholder = "API key (optional for local endpoints)",
    ),
    CUSTOM_OPENAI_COMPATIBLE(
        id = "custom",
        displayName = "Custom OpenAI-Compatible",
        openCodeProviderId = "custom-openai",
        defaultBaseUrl = "",
        defaultModelId = "",
        requiresBaseUrl = true,
        requiresApiKey = false,
        keyPlaceholder = "API key (optional for local endpoints)",
    );

    companion object {
        fun fromId(id: String?): ProviderType =
            entries.firstOrNull { it.id == id } ?: OPENAI
    }
}

enum class MessageRole(val value: String) {
    USER("user"),
    ASSISTANT("assistant"),
    SYSTEM("system");

    companion object {
        fun fromValue(value: String?): MessageRole =
            entries.firstOrNull { it.value == value } ?: USER
    }
}

@Entity(tableName = "providers")
data class ProviderConfigEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    val providerTypeId: String,
    /** OpenCode provider/integration ID (`openai`, `anthropic`, `google`, `openrouter`, or custom slug). */
    val openCodeProviderId: String,
    /** Encrypted with Android Keystore AES-256-GCM; NEVER store plaintext keys in Room. */
    val encryptedApiKey: String,
    val maskedKeyHint: String,
    val baseUrl: String,
    val modelId: String,
    val isDefault: Boolean,
    val lastTestSummary: String = "",
    val lastTestedAtMs: Long = 0L,
    val syncPending: Boolean = false,
    val lastSyncError: String = "",
    val lastSyncedAtMs: Long = 0L,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    val providerType: ProviderType
        get() = ProviderType.fromId(providerTypeId)

    override fun toString(): String =
        "ProviderConfigEntity(id=$id, name=$name, type=$providerTypeId, modelId=$modelId, default=$isDefault, syncPending=$syncPending)"
}

@Entity(
    tableName = "chat_sessions",
    indices = [
        Index(value = ["updatedAtMs"]),
        Index(value = ["isArchived", "updatedAtMs"]),
        Index(value = ["projectName"]),
    ],
)
data class ChatSessionEntity(
    @PrimaryKey
    val localId: String,
    /** Real OpenCode server session ID (e.g. `ses_...`), or null if not yet created / detached. */
    val openCodeSessionId: String?,
    val title: String,
    val isCustomTitle: Boolean = false,
    val projectName: String? = null,
    val projectPath: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
    val reasoningVariant: String? = null,
    val isArchived: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val automationEnabled: Boolean = false,
    val lastPreview: String = "",
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatSessionEntity::class,
            parentColumns = ["localId"],
            childColumns = ["chatLocalId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["chatLocalId", "createdAtMs"]),
    ],
)
data class ChatMessageEntity(
    @PrimaryKey
    val id: String,
    val chatLocalId: String,
    val openCodeMessageId: String? = null,
    val role: String,
    val content: String,
    val attachmentNames: String = "",
    val isError: Boolean = false,
    val createdAtMs: Long,
    val reasoningText: String? = null,
    val reasoningDurationMs: Long? = null,
    val agentLabel: String? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val reasoningTokens: Long? = null,
    val cacheReadTokens: Long? = null,
    val costUsd: Double? = null,
    val toolsJson: String? = null,
) {
    val messageRole: MessageRole
        get() = MessageRole.fromValue(role)
}

/**
 * Room FTS4 virtual index enabling fast full-text search across BOTH conversation titles
 * and individual message bodies. Every row links back to `chatLocalId` and optional `messageId`.
 */
@Fts4
@Entity(tableName = "chat_search_fts")
data class ChatSearchFtsEntity(
    @ColumnInfo(name = "chatLocalId")
    val chatLocalId: String,
    @ColumnInfo(name = "messageId")
    val messageId: String,
    @ColumnInfo(name = "titleText")
    val titleText: String,
    @ColumnInfo(name = "bodyText")
    val bodyText: String,
)

data class ChatSearchHit(
    val localId: String,
    val openCodeSessionId: String?,
    val title: String,
    val isCustomTitle: Boolean,
    val projectName: String?,
    val projectPath: String?,
    val providerId: String?,
    val modelId: String?,
    val isArchived: Boolean,
    val lastPreview: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val matchedSnippet: String?,
)

enum class ProjectTemplate(
    val id: String,
    val displayName: String,
    val languageHint: String,
    val description: String,
) {
    BLANK("blank", "Blank Project", "Plain Text", "Empty project folder with README.md"),
    PYTHON("python", "Python CLI", "Python", "main.py, tests/test_main.py, README.md"),
    NODE_TS("node", "Node / JavaScript", "JavaScript", "package.json, index.js, README.md"),
    KOTLIN("kotlin", "Kotlin / JVM", "Kotlin", "src/Main.kt, README.md"),
    WEB("web", "Static Web App", "HTML/CSS/JS", "index.html, styles.css, app.js"),
    SHELL("shell", "Linux Shell Tools", "Shell", "run.sh, README.md");

    companion object {
        fun fromId(id: String?): ProjectTemplate =
            entries.firstOrNull { it.id == id } ?: BLANK
    }
}

@Entity(
    tableName = "projects",
    indices = [
        Index(value = ["slug"], unique = true),
        Index(value = ["lastOpenedAtMs"]),
    ],
)
data class ProjectEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    val slug: String,
    /** Absolute path on Android app-private storage inside the active Linux rootfs. */
    val hostRootPath: String,
    /** Path inside PRoot Linux userspace (e.g. `/root/workspace/my-app`). */
    val linuxGuestPath: String,
    val languageHint: String,
    val sourceType: String, // "blank", "template", "imported", "duplicated"
    val createdAtMs: Long,
    val lastOpenedAtMs: Long,
)

/**
 * Cached real model entry fetched directly from OpenCode's provider/model API.
 * All capability, pricing, and free-tier flags come strictly from OpenCode metadata — never hardcoded.
 */
@Entity(
    tableName = "cached_catalog_models",
    indices = [
        Index(value = ["providerId"]),
        Index(value = ["isFree"]),
    ],
)
data class CachedCatalogModelEntity(
    /** Composite stable key: `<providerId>/<modelId>`. */
    @PrimaryKey
    val compositeId: String,
    val providerId: String,
    val providerName: String,
    val modelId: String,
    val modelName: String,
    /** True ONLY when OpenCode's own metadata explicitly indicates free / zero cost (pure pricing fact). */
    val isFree: Boolean = false,
    /** True when OpenCode indicates the provider is currently connected (has auth/key). */
    val isConnected: Boolean = false,
    /** True ONLY when the provider is connected (has a saved key) OR is OpenCode's built-in provider. */
    @ColumnInfo(defaultValue = "0")
    val usableNow: Boolean = isConnected || providerId.equals("opencode", ignoreCase = true),
    val requiresApiKey: Boolean = true,
    val contextWindow: Long? = null,
    val maxOutputTokens: Long? = null,
    val costInputPerMillion: Double? = null,
    val costOutputPerMillion: Double? = null,
    val supportsReasoning: Boolean? = null,
    val supportsTools: Boolean? = null,
    val supportsVision: Boolean? = null,
    /** Optional upstream status (e.g. "active", "deprecated", "retired") from real metadata. */
    val status: String? = null,
    /** Comma-separated real reasoning/effort variants returned by OpenCode (empty when model has none). */
    @ColumnInfo(defaultValue = "")
    val variantsCsv: String = "",
    val fetchedAtMs: Long = 0L,
) {
    val variantsList: List<String>
        get() = variantsCsv.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}

@Entity(tableName = "project_model_overrides")
data class ProjectModelOverrideEntity(
    @PrimaryKey
    val projectId: String,
    val openCodeProviderId: String,
    val modelId: String,
    val savedProviderConfigId: String? = null,
    val updatedAtMs: Long,
)

enum class McpTransport(val id: String, val label: String) {
    STDIO("stdio", "Stdio (Local Process)"),
    HTTP("http", "HTTP / SSE (Remote)");

    companion object {
        fun fromId(id: String?): McpTransport =
            entries.firstOrNull { it.id == id } ?: STDIO
    }
}

enum class McpPermissionPolicy(val id: String, val label: String) {
    ASK("ask", "Ask"),
    ALLOW("allow", "Allow"),
    DENY("deny", "Deny");

    companion object {
        fun fromId(id: String?): McpPermissionPolicy =
            entries.firstOrNull { it.id == id } ?: ASK
    }
}

@Entity(tableName = "mcp_servers")
data class McpServerEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    val transportId: String,
    val enabled: Boolean = true,
    val command: String = "",
    val argsJson: String = "[]",
    /** Keystore-encrypted JSON map of env secrets; NEVER logged or stored in plaintext. */
    val encryptedEnvJson: String = "",
    val envKeysHint: String = "",
    val endpointUrl: String = "",
    /** Must be true (explicit user consent) before executing a local stdio command. */
    val consentApproved: Boolean = false,
    val serverPermissionId: String = McpPermissionPolicy.ASK.id,
    /** JSON map of toolName -> permission policy id ("ask", "allow", "deny"). */
    val toolPermissionsJson: String = "{}",
    val lastStatus: String = "Not tested",
    /** JSON array of discovered tool objects: [{name, description}]. Treated strictly as untrusted data. */
    val lastToolsJson: String = "[]",
    val lastLogs: String = "",
    val lastCheckedAtMs: Long = 0L,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    val transport: McpTransport
        get() = McpTransport.fromId(transportId)

    val mcpTransport: McpTransport
        get() = transport

    val serverPermission: McpPermissionPolicy
        get() = McpPermissionPolicy.fromId(serverPermissionId)

    val defaultPolicy: McpPermissionPolicy
        get() = serverPermission

    val userConsented: Boolean
        get() = consentApproved

    val cachedToolsJson: String
        get() = lastToolsJson

    val lastError: String
        get() = lastLogs
}

@Entity(tableName = "installed_plugins")
data class InstalledPluginEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    val publisher: String,
    val version: String,
    val compatibility: String,
    val sourceUrl: String,
    val manifestSha256: String,
    val packageSha256: String,
    val requestedPermissionsJson: String = "[]",
    val approvedPermissionsJson: String = "[]",
    val configJson: String = "{}",
    val enabled: Boolean = true,
    val installPath: String = "",
    val installedAtMs: Long,
    val updatedAtMs: Long,
) {
    val sha256: String get() = packageSha256
    val permissionsJson: String get() = approvedPermissionsJson.ifBlank { requestedPermissionsJson }
    val installedPath: String get() = installPath
}

@Entity(
    tableName = "cached_announcements",
    indices = [
        Index(value = ["createdAtMs"]),
    ],
)
data class CachedAnnouncementEntity(
    @PrimaryKey
    val id: String,
    val type: String, // "update", "info", "maintenance"
    val title: String,
    val message: String,
    val startsAtMs: Long? = null,
    val endsAtMs: Long? = null,
    val blocking: Boolean = false,
    val minVersion: String? = null,
    val createdAtMs: Long = 0L,
    val fetchedAtMs: Long = 0L,
)

enum class InstallPipeline(val id: String) {
    LINUX("LINUX"),
    OPENCODE("OPENCODE");

    companion object {
        fun fromId(id: String?): InstallPipeline =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: LINUX
    }
}

enum class InstallStageStatus(val id: String) {
    PENDING("PENDING"),
    RUNNING("RUNNING"),
    DONE("DONE"),
    FAILED("FAILED"),
    CANCELLED("CANCELLED");

    companion object {
        fun fromId(id: String?): InstallStageStatus =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: PENDING
    }
}

/**
 * Durable per-stage installation state machine record persisted in Room.
 * Enables crash-safe and reboot-safe resume from the exact interrupted stage.
 */
@Entity(
    tableName = "install_stage_records",
    primaryKeys = ["job_id", "stage"],
    indices = [
        Index(value = ["pipeline", "distro_id", "updated_at"]),
    ],
)
data class InstallStageRecordEntity(
    @ColumnInfo(name = "job_id")
    val jobId: String,
    @ColumnInfo(name = "pipeline")
    val pipeline: String,
    @ColumnInfo(name = "distro_id")
    val distroId: String,
    @ColumnInfo(name = "stage")
    val stage: String,
    @ColumnInfo(name = "status")
    val status: String, // PENDING, RUNNING, DONE, FAILED, CANCELLED
    @ColumnInfo(name = "attempt")
    val attempt: Int = 0,
    @ColumnInfo(name = "last_error")
    val lastError: String? = null,
    @ColumnInfo(name = "bytes_done")
    val bytesDone: Long = 0L,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = 0L,
) {
    val stageStatus: InstallStageStatus
        get() = InstallStageStatus.fromId(status)
}

/**
 * Audit log entry for every `infinity_automation_mcp` tool attempt (allowed, denied, or blocked).
 * Typed text is redacted in [summary] by default; [typedTextRaw] is only revealed per entry on user tap.
 */
@Entity(
    tableName = "automation_logs",
    indices = [
        Index(value = ["timestampMs"]),
    ],
)
data class AutomationLogEntity(
    @PrimaryKey
    val id: String,
    val timestampMs: Long,
    val chatLocalId: String? = null,
    val toolName: String,
    val targetPackage: String,
    /** "ALLOWED", "DENIED", "BLOCKED", "ERROR" */
    val outcome: String,
    /** Always safe/redacted summary (never contains raw typed text). */
    val summary: String,
    /** Optional raw typed text for `automation_type_text`; hidden in UI until explicit per-entry "Show". */
    val typedTextRaw: String? = null,
)



