package com.infinitycode.data

import com.infinitycode.data.db.ChatDao
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.ChatSearchHit
import com.infinitycode.data.db.ChatSessionEntity
import com.infinitycode.data.db.MessageRole
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ChatHistoryFilter {
    ALL,
    PROJECTS,
    ARCHIVED,
}

class ChatRepository(private val chatDao: ChatDao) {

    fun observeHistory(
        filter: ChatHistoryFilter,
        query: String,
        selectedProject: String? = null,
    ): Flow<List<ChatSearchHit>> {
        val sanitized = buildFtsQuery(query)
        val archived = filter == ChatHistoryFilter.ARCHIVED
        val projectsOnly = if (filter == ChatHistoryFilter.PROJECTS) 1 else 0
        val projectFilter = if (filter == ChatHistoryFilter.PROJECTS) selectedProject?.ifBlank { null } else null

        if (sanitized != null) {
            return chatDao.searchChatsFts(
                ftsQuery = sanitized,
                archived = archived,
                projectsOnly = projectsOnly,
                projectFilter = projectFilter,
            )
        }

        val sourceFlow = when (filter) {
            ChatHistoryFilter.ALL -> chatDao.observeSessionsByArchive(archived = false)
            ChatHistoryFilter.ARCHIVED -> chatDao.observeSessionsByArchive(archived = true)
            ChatHistoryFilter.PROJECTS -> {
                if (!projectFilter.isNullOrBlank()) {
                    chatDao.observeSessionsForProject(projectFilter)
                } else {
                    chatDao.observeProjectSessions()
                }
            }
        }
        return sourceFlow.map { sessions ->
            sessions.map { s ->
                ChatSearchHit(
                    localId = s.localId,
                    openCodeSessionId = s.openCodeSessionId,
                    title = s.title,
                    isCustomTitle = s.isCustomTitle,
                    projectName = s.projectName,
                    projectPath = s.projectPath,
                    providerId = s.providerId,
                    modelId = s.modelId,
                    isArchived = s.isArchived,
                    lastPreview = s.lastPreview,
                    createdAtMs = s.createdAtMs,
                    updatedAtMs = s.updatedAtMs,
                    matchedSnippet = null,
                )
            }
        }
    }

    fun observeDistinctProjects(): Flow<List<String>> = chatDao.observeDistinctProjects()

    fun observeSession(localId: String): Flow<ChatSessionEntity?> = chatDao.observeSession(localId)

    suspend fun getSession(localId: String): ChatSessionEntity? = chatDao.getSession(localId)

    fun observeMessages(chatLocalId: String): Flow<List<ChatMessageEntity>> = chatDao.observeMessages(chatLocalId)

    /** Latest [limit] messages, oldest first — the chat window AntiGem-style paging starts from. */
    fun observeLatestMessages(chatLocalId: String, limit: Int = 200): Flow<List<ChatMessageEntity>> =
        chatDao.observeLatestMessages(chatLocalId, limit).map { it.sortedBy { m -> m.createdAtMs } }

    /** Messages older than [beforeMs], oldest first (one page for load-older). */
    suspend fun getOlderMessages(chatLocalId: String, beforeMs: Long, limit: Int = 200): List<ChatMessageEntity> =
        chatDao.getOlderMessages(chatLocalId, beforeMs, limit).sortedBy { it.createdAtMs }

    suspend fun getMessages(chatLocalId: String): List<ChatMessageEntity> = chatDao.getMessages(chatLocalId)

    suspend fun createSession(
        openCodeSessionId: String?,
        title: String = "New chat",
        isCustomTitle: Boolean = false,
        projectName: String? = null,
        projectPath: String? = null,
        providerId: String? = null,
        modelId: String? = null,
        reasoningVariant: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): ChatSessionEntity {
        val entity = ChatSessionEntity(
            localId = "chat_" + UUID.randomUUID().toString(),
            openCodeSessionId = openCodeSessionId,
            title = title.ifBlank { "New chat" },
            isCustomTitle = isCustomTitle,
            projectName = projectName?.trim()?.ifBlank { null },
            projectPath = projectPath?.trim()?.ifBlank { null },
            providerId = providerId,
            modelId = modelId,
            reasoningVariant = reasoningVariant?.trim()?.ifBlank { null },
            isArchived = false,
            lastPreview = "",
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
        )
        chatDao.upsertSessionWithFts(entity)
        return entity
    }

    suspend fun appendMessage(
        chatLocalId: String,
        role: MessageRole,
        content: String,
        attachmentNames: String = "",
        openCodeMessageId: String? = null,
        isError: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        reasoningText: String? = null,
        reasoningDurationMs: Long? = null,
        agentLabel: String? = null,
        inputTokens: Long? = null,
        outputTokens: Long? = null,
        reasoningTokens: Long? = null,
        cacheReadTokens: Long? = null,
        costUsd: Double? = null,
        toolsJson: String? = null,
    ): ChatMessageEntity {
        val session = chatDao.getSession(chatLocalId)
        val message = ChatMessageEntity(
            id = "msg_" + UUID.randomUUID().toString(),
            chatLocalId = chatLocalId,
            openCodeMessageId = openCodeMessageId,
            role = role.value,
            content = content,
            attachmentNames = attachmentNames,
            isError = isError,
            createdAtMs = nowMs,
            reasoningText = reasoningText?.takeIf { it.isNotBlank() },
            reasoningDurationMs = reasoningDurationMs?.takeIf { it > 0L },
            agentLabel = agentLabel?.takeIf { it.isNotBlank() },
            inputTokens = inputTokens?.takeIf { it >= 0L },
            outputTokens = outputTokens?.takeIf { it >= 0L },
            reasoningTokens = reasoningTokens?.takeIf { it >= 0L },
            cacheReadTokens = cacheReadTokens?.takeIf { it >= 0L },
            costUsd = costUsd?.takeIf { it >= 0.0 },
            toolsJson = toolsJson?.takeIf { it.isNotBlank() },
        )
        chatDao.upsertMessageWithFts(message, session?.title.orEmpty())

        val preview = content.replace('\n', ' ').trim().take(120)
        chatDao.updatePreview(chatLocalId, preview, nowMs)

        // Auto-title from the first user message unless the user already renamed the chat.
        if (role == MessageRole.USER && session != null && !session.isCustomTitle &&
            (session.title == "New chat" || session.title.isBlank())
        ) {
            val autoTitle = deriveAutoTitle(content)
            if (autoTitle.isNotBlank()) {
                chatDao.renameSessionWithFts(chatLocalId, autoTitle, isCustomTitle = false, updatedAtMs = nowMs)
            }
        }
        return message
    }

    suspend fun updateMessageContent(
        message: ChatMessageEntity,
        newContent: String,
        isError: Boolean = false,
        openCodeMessageId: String? = message.openCodeMessageId,
        nowMs: Long = System.currentTimeMillis(),
    ): ChatMessageEntity {
        val session = chatDao.getSession(message.chatLocalId)
        val updated = message.copy(
            content = newContent,
            isError = isError,
            openCodeMessageId = openCodeMessageId,
        )
        chatDao.upsertMessageWithFts(updated, session?.title.orEmpty())
        val preview = newContent.replace('\n', ' ').trim().take(120)
        if (preview.isNotBlank()) {
            chatDao.updatePreview(message.chatLocalId, preview, nowMs)
        }
        return updated
    }

    suspend fun deleteMessage(chatLocalId: String, messageId: String) {
        chatDao.deleteFtsForMessage(chatLocalId, messageId)
        chatDao.deleteMessageById(messageId)
    }

    suspend fun renameSession(localId: String, newTitle: String, nowMs: Long = System.currentTimeMillis()) {
        val cleaned = newTitle.trim().take(80)
        if (cleaned.isEmpty()) return
        chatDao.renameSessionWithFts(localId, cleaned, isCustomTitle = true, updatedAtMs = nowMs)
    }

    suspend fun setArchived(localId: String, archived: Boolean, nowMs: Long = System.currentTimeMillis()) {
        chatDao.setArchived(localId, archived, nowMs)
    }

    suspend fun setAutomationEnabled(localId: String, enabled: Boolean, nowMs: Long = System.currentTimeMillis()) {
        chatDao.setAutomationEnabled(localId, enabled, nowMs)
    }

    suspend fun updateOpenCodeSessionId(localId: String, openCodeSessionId: String?, nowMs: Long = System.currentTimeMillis()) {
        chatDao.updateOpenCodeSessionId(localId, openCodeSessionId, nowMs)
    }

    suspend fun updateProviderAndModel(localId: String, providerId: String?, modelId: String?, nowMs: Long = System.currentTimeMillis()) {
        chatDao.updateProviderAndModel(localId, providerId, modelId, nowMs)
    }

    suspend fun setReasoningVariant(localId: String, variant: String?, nowMs: Long = System.currentTimeMillis()) {
        chatDao.setReasoningVariant(localId, variant?.trim()?.ifBlank { null }, nowMs)
    }

    suspend fun updateProject(localId: String, projectName: String?, projectPath: String?, nowMs: Long = System.currentTimeMillis()) {
        val cleanedName = projectName?.trim()?.ifBlank { null }
        chatDao.updateProject(localId, cleanedName, projectPath?.trim()?.ifBlank { null }, nowMs)
        val session = chatDao.getSession(localId)
        if (session != null) {
            chatDao.upsertSessionWithFts(session.copy(projectName = cleanedName, updatedAtMs = nowMs))
        }
    }

    suspend fun deleteSession(localId: String) {
        chatDao.deleteSessionWithFts(localId)
    }

    /**
     * Forks an existing chat (active or archived) into a brand-new independent chat session.
     *
     * Guarantees:
     * - Original chat and its messages are never mutated.
     * - Copies messages chronologically up to and including [upToMessageId] (or all messages when null).
     * - Never reuses [sourceLocalId]'s `openCodeSessionId`; uses [newOpenCodeSessionId] only if distinct.
     * - Forked chat always starts active (`isArchived = false`) with `isCustomTitle = true`.
     */
    suspend fun forkSession(
        sourceLocalId: String,
        upToMessageId: String? = null,
        customTitle: String? = null,
        newOpenCodeSessionId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): ChatSessionEntity? {
        val source = chatDao.getSession(sourceLocalId) ?: return null
        val allMessages = chatDao.getMessages(sourceLocalId)
        val messagesToCopy = if (upToMessageId.isNullOrBlank()) {
            allMessages
        } else {
            val forkIndex = allMessages.indexOfFirst { it.id == upToMessageId }
            if (forkIndex < 0) return null
            allMessages.subList(0, forkIndex + 1)
        }

        val resolvedTitle = customTitle
            ?.trim()
            ?.take(80)
            ?.ifBlank { null }
            ?: defaultForkTitle(source.title)

        // Never reuse the source chat's OpenCode session ID under any circumstance.
        val safeRemoteSessionId = newOpenCodeSessionId
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != source.openCodeSessionId }

        val forkedLocalId = "chat_" + UUID.randomUUID().toString()
        val lastPreview = messagesToCopy
            .lastOrNull()
            ?.content
            ?.replace('\n', ' ')
            ?.trim()
            ?.take(120)
            .orEmpty()

        val forkedSession = ChatSessionEntity(
            localId = forkedLocalId,
            openCodeSessionId = safeRemoteSessionId,
            title = resolvedTitle,
            isCustomTitle = true,
            projectName = source.projectName,
            projectPath = source.projectPath,
            providerId = source.providerId,
            modelId = source.modelId,
            reasoningVariant = source.reasoningVariant,
            isArchived = false,
            automationEnabled = source.automationEnabled,
            lastPreview = lastPreview,
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
        )

        val copiedMessages = messagesToCopy.map { original ->
            original.copy(
                id = "msg_" + UUID.randomUUID().toString(),
                chatLocalId = forkedLocalId,
                openCodeMessageId = null,
            )
        }

        chatDao.forkSessionWithMessagesAndFts(
            forkedSession = forkedSession,
            copiedMessages = copiedMessages,
        )
        return forkedSession
    }

    companion object {
        fun defaultForkTitle(originalTitle: String): String {
            val base = originalTitle.trim().ifBlank { "New chat" }
            val suffix = " (fork)"
            val maxBase = (80 - suffix.length).coerceAtLeast(1)
            return base.take(maxBase).trimEnd() + suffix
        }

        /**
         * Safely converts user search input into an FTS4 prefix query so punctuation or
         * unbalanced quotes can never cause an SQLite FTS syntax exception.
         */
        fun buildFtsQuery(raw: String): String? {
            val tokens = raw.trim()
                .split(Regex("\\s+"))
                .map { token -> token.replace(Regex("[^\\p{L}\\p{N}_-]"), "") }
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return null
            return tokens.joinToString(" ") { "$it*" }
        }

        fun deriveAutoTitle(firstPrompt: String): String {
            val singleLine = firstPrompt
                .replace(Regex("\\s+"), " ")
                .trim()
                .trimStart('#', '-', '*', '>', '`', ' ')
            if (singleLine.isEmpty()) return "New chat"
            return if (singleLine.length <= 48) {
                singleLine
            } else {
                singleLine.take(45).substringBeforeLast(' ', singleLine.take(45)).trimEnd() + "…"
            }
        }
    }
}
