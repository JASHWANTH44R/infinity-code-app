package com.infinitycode.viewmodel

import com.infinitycode.data.ChatHistoryFilter
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.ChatSearchHit
import com.infinitycode.data.db.ChatSessionEntity
import com.infinitycode.data.db.ProjectModelOverrideEntity
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.engine.ModelValidationResult
import com.infinitycode.engine.OpenCodeFormField
import com.infinitycode.engine.ProviderTestResult
import com.infinitycode.included.IncludedModel
import com.infinitycode.included.IncludedModelsAvailability
import com.infinitycode.included.OpenCodeFreeModelEntry
import com.infinitycode.included.OpenCodeFreeModelsAvailability
import com.infinitycode.model.CustomAgentConfig

enum class ChatAgentMode(
    val id: String,
    val displayName: String,
    val subtitle: String,
) {
    AGENT("agent", "Agent", "Autonomous coding, file edits, and tool calls"),
    PLAN("plan", "Plan", "Design an implementation plan before changing files"),
    ASK("ask", "Ask", "Answer questions and explain code without editing files");

    companion object {
        fun fromId(id: String?): ChatAgentMode =
            entries.firstOrNull { it.id == id } ?: AGENT
    }
}

enum class ChatPermissionPolicy(
    val id: String,
    val displayName: String,
    val subtitle: String,
) {
    APPROVE_FOR_ME("approve_for_me", "Approve for me", "Ask before running risky commands or writes"),
    AUTO_APPROVE("auto_approve", "Auto-approve", "Allow safe workspace edits and tools automatically"),
    READ_ONLY("read_only", "Read-only", "Inspect code only; block writes and shell commands"),
    OPENCODE_RULES("opencode_rules", "OpenCode rules", "Use OpenCode's own rules from its config");

    companion object {
        fun fromId(id: String?): ChatPermissionPolicy =
            entries.firstOrNull { it.id == id } ?: APPROVE_FOR_ME
    }
}

data class ComposerAttachment(
    val uriString: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
)

data class SessionUsageSummary(
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val reasoningTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val totalCostUsd: Double? = null,
    val contextWindowTokens: Long? = null,
) {
    val totalTokens: Long get() = inputTokens + outputTokens + reasoningTokens
    val hasAnyUsage: Boolean get() = totalTokens > 0L || cacheReadTokens > 0L || (totalCostUsd != null && totalCostUsd > 0.0)
    val contextPercentUsed: Int?
        get() {
            val ctx = contextWindowTokens ?: return null
            if (ctx <= 0L || totalTokens <= 0L) return null
            return ((totalTokens * 100L) / ctx).toInt().coerceIn(0, 100)
        }
}

/**
 * A `permission.asked` request the agent is paused on. Shown in chat so the user can
 * allow/deny it; without a reply the turn would wait (and display "Running …") forever.
 */
data class PendingPermission(
    val requestId: String,
    val sessionId: String = "",
    val action: String,
    val resources: List<String> = emptyList(),
    val message: String = "",
)

enum class ToolCardStatus { RUNNING, SUCCESS, FAILED, WAITING_PERMISSION }

/** One live/persisted tool invocation shown as a card in chat. */
data class ToolCardUiState(
    val id: String,
    val name: String,
    val status: ToolCardStatus = ToolCardStatus.RUNNING,
    val input: String = "",
    val output: String = "",
)

/** A typed answer value for one form field, built by the form dialog. */
sealed interface FormAnswerValue {
    data class Text(val value: String) : FormAnswerValue
    data class Bool(val value: Boolean) : FormAnswerValue
    data class Number(val value: Double) : FormAnswerValue
    data class Integer(val value: Long) : FormAnswerValue
    data class Multi(val values: List<String>) : FormAnswerValue
}

/** A `form.created` the agent is paused on, shown as a dialog until answered/cancelled. */
data class PendingForm(
    val formId: String,
    val sessionId: String,
    val title: String = "",
    val fields: List<OpenCodeFormField> = emptyList(),
)

/** A prompt typed while a turn was running; dispatched when that chat's turn finishes. */
data class QueuedPrompt(
    val text: String,
    val attachments: List<ComposerAttachment> = emptyList(),
    val chatLocalId: String? = null,
    val pendingDraftToken: String? = null,
)

/** Whether [this] queued prompt belongs to the chat currently on screen. */
internal fun QueuedPrompt.belongsToActiveChat(
    activeChatId: String?,
    activeDraftToken: String?,
): Boolean = when {
    chatLocalId != null -> chatLocalId == activeChatId
    pendingDraftToken != null -> pendingDraftToken == activeDraftToken
    else -> true
}

/** Moves prompts queued for an unsaved draft onto the Room chat that draft just became. */
internal fun List<QueuedPrompt>.bindDraftPromptsToChat(
    draftToken: String,
    chatLocalId: String,
): List<QueuedPrompt> = map { queued ->
    if (queued.pendingDraftToken == draftToken) {
        queued.copy(chatLocalId = chatLocalId, pendingDraftToken = null)
    } else {
        queued
    }
}

/**
 * Whether the head queued prompt may dispatch right now. A queued prompt is never dropped
 * just because the server is momentarily down or another chat's turn is still running: it
 * stays queued and retries on turn completion / server recovery. A null [queuedChatLocalId]
 * (typed in a brand-new chat before its local session existed) belongs to the active chat.
 */
internal fun shouldDrainQueuedPrompt(
    queuedChatLocalId: String?,
    activeChatId: String?,
    isStreaming: Boolean,
    isServerAlive: Boolean,
    queuedDraftToken: String? = null,
    activeDraftToken: String? = null,
): Boolean = !isStreaming && isServerAlive && when {
    queuedChatLocalId != null -> queuedChatLocalId == activeChatId
    queuedDraftToken != null -> queuedDraftToken == activeDraftToken
    else -> true
}

data class ChatTurnUiState(
    val isStreaming: Boolean = false,
    val streamingText: String = "",
    val streamingReasoning: String = "",
    val reasoningStartedAtMs: Long? = null,
    val streamingStatus: String = "",
    val errorMessage: String? = null,
    val canRetryLastPrompt: Boolean = false,
    val isSessionMissingOnServer: Boolean = false,
    val missingSessionMessage: String? = null,
    val pendingPermission: PendingPermission? = null,
    val activeToolCards: List<ToolCardUiState> = emptyList(),
    val pendingForm: PendingForm? = null,
)

data class ChatScreenUiState(
    val activeChatId: String? = null,
    /** Distinguishes an empty unsaved chat from another empty chat while its first turn starts. */
    val pendingDraftToken: String? = null,
    val activeSession: ChatSessionEntity? = null,
    val messages: List<ChatMessageEntity> = emptyList(),
    val composerText: String = "",
    val attachments: List<ComposerAttachment> = emptyList(),
    val agentMode: ChatAgentMode = ChatAgentMode.AGENT,
    val permissionPolicy: ChatPermissionPolicy = ChatPermissionPolicy.APPROVE_FOR_ME,
    val customAgents: List<CustomAgentConfig> = emptyList(),
    val selectedCustomAgentId: String? = null,
    val selectedProviderId: String? = null,
    val selectedCatalogProviderId: String? = null,
    val selectedCatalogModelId: String? = null,
    val activeModelDisplayLabel: String? = null,
    /** Actual selected model name (displayName) without group/provider prefix; used by composer chip. */
    val activeModelName: String? = null,
    val activeModelIsFree: Boolean = false,
    val activeModelContextWindow: Long? = null,
    val activeModelVariants: List<String> = emptyList(),
    val activeModelSupportsReasoning: Boolean = false,
    val selectedReasoningVariant: String? = null,
    val pendingProjectName: String? = null,
    val isStreaming: Boolean = false,
    val streamingText: String = "",
    val streamingReasoning: String = "",
    val reasoningStartedAtMs: Long? = null,
    val streamingStatus: String = "",
    val sessionUsage: SessionUsageSummary = SessionUsageSummary(),
    val availableCommands: List<com.infinitycode.engine.OpenCodeCommand> = emptyList(),
    val isLoadingCommands: Boolean = false,
    val commandsError: String? = null,
    val hasWebSearchTool: Boolean = false,
    val errorMessage: String? = null,
    val canRetryLastPrompt: Boolean = false,
    val isSessionMissingOnServer: Boolean = false,
    val missingSessionMessage: String? = null,
    val isOnline: Boolean = true,
    val isCreatingSession: Boolean = false,
    val pendingPermission: PendingPermission? = null,
    val activeToolCards: List<ToolCardUiState> = emptyList(),
    val pendingForm: PendingForm? = null,
    val queuedPrompts: List<QueuedPrompt> = emptyList(),
    val hasOlderMessages: Boolean = false,
    /** Chat whose turn is currently streaming (may differ from the displayed chat). */
    val activeTurnChatId: String? = null,
    /** Chats with a turn currently running (for background indicators). */
    val runningChatIds: Set<String> = emptySet(),
    /** Turn-local UI state so concurrent streams never overwrite each other's output or approvals. */
    val turnUiByChat: Map<String, ChatTurnUiState> = emptyMap(),
)

data class ModelCatalogUiState(
    val models: List<CachedCatalogModelEntity> = emptyList(),
    val projectOverrides: List<ProjectModelOverrideEntity> = emptyList(),
    val activeProjectId: String? = null,
    val activeProjectName: String? = null,
    val defaultCatalogProviderId: String = "",
    val defaultCatalogModelId: String = "",
    val isRefreshing: Boolean = false,
    val isShowingCached: Boolean = false,
    val lastRefreshedAtMs: Long = 0L,
    val catalogError: String? = null,
    val emptyReason: String? = null,
    val firstRunNoFreeModelsNotice: String? = null,
    val isValidating: Boolean = false,
    val validationResult: ModelValidationResult? = null,
    /** Provider ids connected through OpenCode's authenticated registry (no Room entry needed). */
    val connectedProviderIds: Set<String> = emptySet(),
    /** Admin-provided models (last-known list, including disabled entries for admin edits). */
    val includedModels: List<IncludedModel> = emptyList(),
    val includedAvailability: IncludedModelsAvailability = IncludedModelsAvailability.IDLE,
    val includedError: String? = null,
    /** Admin-controlled visibility allowlist for OpenCode's own free models. */
    val openCodeFreeAllowlist: List<OpenCodeFreeModelEntry> = emptyList(),
    val openCodeFreeAllowlistAvailability: OpenCodeFreeModelsAvailability =
        OpenCodeFreeModelsAvailability.IDLE,
    val openCodeFreeAllowlistError: String? = null,
    val openCodeFreeCatalogCount: Int = 0,
    val openCodeFreeAllowedMatchCount: Int = 0,
    val openCodeFreeAllowlistEnabledCount: Int = 0,
    val showNoOpenCodeFreeModelsNotice: Boolean = false,
) {
    val includedUnavailable: Boolean get() = includedAvailability == IncludedModelsAvailability.UNAVAILABLE
}

data class HistoryScreenUiState(
    val filter: ChatHistoryFilter = ChatHistoryFilter.ALL,
    val searchQuery: String = "",
    val selectedProjectFilter: String? = null,
    val distinctProjects: List<String> = emptyList(),
    val items: List<ChatSearchHit> = emptyList(),
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val runningChatIds: Set<String> = emptySet(),
)

data class ProviderUiState(
    val providers: List<ProviderConfigEntity> = emptyList(),
    val isTesting: Boolean = false,
    val testResult: ProviderTestResult? = null,
    val isSaving: Boolean = false,
    val statusBanner: String? = null,
    val errorMessage: String? = null,
    val fetchedModels: List<String> = emptyList(),
    val isFetchingModels: Boolean = false,
)
