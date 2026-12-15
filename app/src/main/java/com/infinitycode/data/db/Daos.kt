package com.infinitycode.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ProviderDao {
    @Query("SELECT * FROM providers ORDER BY isDefault DESC, updatedAtMs DESC")
    fun observeAll(): Flow<List<ProviderConfigEntity>>

    @Query("SELECT * FROM providers ORDER BY isDefault DESC, updatedAtMs DESC")
    suspend fun getAll(): List<ProviderConfigEntity>

    @Query("SELECT * FROM providers WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProviderConfigEntity?

    @Query("SELECT * FROM providers WHERE isDefault = 1 LIMIT 1")
    suspend fun getDefault(): ProviderConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(provider: ProviderConfigEntity)

    @Query("UPDATE providers SET isDefault = 0 WHERE id != :activeId")
    suspend fun clearDefaultExcept(activeId: String)

    @Query("DELETE FROM providers WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM providers WHERE syncPending = 1 ORDER BY updatedAtMs DESC")
    suspend fun getPendingSyncProviders(): List<ProviderConfigEntity>

    @Query(
        """
        UPDATE providers
        SET syncPending = :syncPending,
            lastSyncError = :lastSyncError,
            lastSyncedAtMs = :lastSyncedAtMs
        WHERE id = :id
        """
    )
    suspend fun updateSyncState(
        id: String,
        syncPending: Boolean,
        lastSyncError: String,
        lastSyncedAtMs: Long,
    )

    @Transaction
    suspend fun saveAndOptionallySetDefault(provider: ProviderConfigEntity, duplicateIdsToRemove: List<String> = emptyList()) {
        for (dupId in duplicateIdsToRemove) {
            if (dupId != provider.id) {
                deleteById(dupId)
            }
        }
        if (provider.isDefault) {
            clearDefaultExcept(provider.id)
        }
        upsert(provider)
    }
}

@Dao
interface ChatDao {
    @Query(
        """
        SELECT * FROM chat_sessions
        WHERE isArchived = :archived
        ORDER BY updatedAtMs DESC
        """
    )
    fun observeSessionsByArchive(archived: Boolean): Flow<List<ChatSessionEntity>>

    @Query(
        """
        SELECT * FROM chat_sessions
        WHERE isArchived = 0 AND projectName IS NOT NULL AND projectName != ''
        ORDER BY updatedAtMs DESC
        """
    )
    fun observeProjectSessions(): Flow<List<ChatSessionEntity>>

    @Query(
        """
        SELECT * FROM chat_sessions
        WHERE isArchived = 0 AND projectName = :projectName
        ORDER BY updatedAtMs DESC
        """
    )
    fun observeSessionsForProject(projectName: String): Flow<List<ChatSessionEntity>>

    @Query(
        """
        SELECT DISTINCT projectName FROM chat_sessions
        WHERE projectName IS NOT NULL AND projectName != ''
        ORDER BY projectName ASC
        """
    )
    fun observeDistinctProjects(): Flow<List<String>>

    @Query("SELECT * FROM chat_sessions WHERE localId = :localId LIMIT 1")
    fun observeSession(localId: String): Flow<ChatSessionEntity?>

    @Query("SELECT * FROM chat_sessions WHERE localId = :localId LIMIT 1")
    suspend fun getSession(localId: String): ChatSessionEntity?

    @Query("SELECT COUNT(*) FROM chat_sessions")
    suspend fun countAllSessions(): Int

    @Query("SELECT * FROM chat_messages WHERE chatLocalId = :chatLocalId ORDER BY createdAtMs ASC")
    fun observeMessages(chatLocalId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE chatLocalId = :chatLocalId ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeLatestMessages(chatLocalId: String, limit: Int): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE chatLocalId = :chatLocalId AND createdAtMs < :beforeMs ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun getOlderMessages(chatLocalId: String, beforeMs: Long, limit: Int): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE chatLocalId = :chatLocalId ORDER BY createdAtMs ASC")
    suspend fun getMessages(chatLocalId: String): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: ChatSessionEntity)

    @Update
    suspend fun updateSession(session: ChatSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: ChatMessageEntity)

    @Query("DELETE FROM chat_messages WHERE id = :messageId")
    suspend fun deleteMessageById(messageId: String)

    @Query("DELETE FROM chat_sessions WHERE localId = :localId")
    suspend fun deleteSessionById(localId: String)

    @Query("UPDATE chat_sessions SET title = :title, isCustomTitle = :isCustomTitle, updatedAtMs = :updatedAtMs WHERE localId = :localId")
    suspend fun updateTitle(localId: String, title: String, isCustomTitle: Boolean, updatedAtMs: Long)

    @Query("UPDATE chat_sessions SET isArchived = :archived, updatedAtMs = :updatedAtMs WHERE localId = :localId")
    suspend fun setArchived(localId: String, archived: Boolean, updatedAtMs: Long)

    @Query("UPDATE chat_sessions SET automationEnabled = :enabled, updatedAtMs = :updatedAtMs WHERE localId = :localId")
    suspend fun setAutomationEnabled(localId: String, enabled: Boolean, updatedAtMs: Long)

    @Query("UPDATE chat_sessions SET openCodeSessionId = :openCodeSessionId, updatedAtMs = :updatedAtMs WHERE localId = :localId")
    suspend fun updateOpenCodeSessionId(localId: String, openCodeSessionId: String?, updatedAtMs: Long)

    @Query("UPDATE chat_sessions SET providerId = :providerId, modelId = :modelId, updatedAtMs = :updatedAtMs WHERE localId = :localId")
    suspend fun updateProviderAndModel(localId: String, providerId: String?, modelId: String?, updatedAtMs: Long)

    @Query("UPDATE chat_sessions SET reasoningVariant = :variant, updatedAtMs = :updatedAtMs WHERE localId = :localId")
    suspend fun setReasoningVariant(localId: String, variant: String?, updatedAtMs: Long)

    @Query("UPDATE chat_sessions SET projectName = :projectName, projectPath = :projectPath, updatedAtMs = :updatedAtMs WHERE localId = :localId")
    suspend fun updateProject(localId: String, projectName: String?, projectPath: String?, updatedAtMs: Long)

    @Query("UPDATE chat_sessions SET lastPreview = :preview, updatedAtMs = :updatedAtMs WHERE localId = :localId")
    suspend fun updatePreview(localId: String, preview: String, updatedAtMs: Long)

    // --- FTS4 full-text search table maintenance ---

    @Insert
    suspend fun insertFtsRow(entry: ChatSearchFtsEntity)

    @Query("DELETE FROM chat_search_fts WHERE chatLocalId = :chatLocalId")
    suspend fun deleteFtsForChat(chatLocalId: String)

    @Query("DELETE FROM chat_search_fts WHERE chatLocalId = :chatLocalId AND messageId = :messageId")
    suspend fun deleteFtsForMessage(chatLocalId: String, messageId: String)

    /**
     * Full-text search across BOTH conversation titles and message text using parameterized FTS4 MATCH.
     * Supports filtering by archive status and optional project filter.
     */
    @Query(
        """
        SELECT s.localId, s.openCodeSessionId, s.title, s.isCustomTitle,
               s.projectName, s.projectPath, s.providerId, s.modelId,
               s.isArchived, s.lastPreview, s.createdAtMs, s.updatedAtMs,
               (
                   SELECT f2.bodyText FROM chat_search_fts f2
                   WHERE f2.chatLocalId = s.localId
                     AND f2.messageId != ''
                     AND chat_search_fts MATCH :ftsQuery
                   LIMIT 1
               ) AS matchedSnippet
        FROM chat_sessions s
        WHERE s.localId IN (
            SELECT DISTINCT chatLocalId FROM chat_search_fts
            WHERE chat_search_fts MATCH :ftsQuery
        )
        AND s.isArchived = :archived
        AND (:projectsOnly = 0 OR (s.projectName IS NOT NULL AND s.projectName != ''))
        AND (:projectFilter IS NULL OR s.projectName = :projectFilter)
        ORDER BY s.updatedAtMs DESC
        """
    )
    fun searchChatsFts(
        ftsQuery: String,
        archived: Boolean,
        projectsOnly: Int,
        projectFilter: String?,
    ): Flow<List<ChatSearchHit>>

    @Transaction
    suspend fun upsertSessionWithFts(session: ChatSessionEntity) {
        upsertSession(session)
        deleteFtsForMessage(session.localId, "")
        insertFtsRow(
            ChatSearchFtsEntity(
                chatLocalId = session.localId,
                messageId = "",
                titleText = session.title,
                bodyText = session.projectName.orEmpty(),
            )
        )
    }

    @Transaction
    suspend fun upsertMessageWithFts(message: ChatMessageEntity, sessionTitle: String) {
        upsertMessage(message)
        deleteFtsForMessage(message.chatLocalId, message.id)
        insertFtsRow(
            ChatSearchFtsEntity(
                chatLocalId = message.chatLocalId,
                messageId = message.id,
                titleText = sessionTitle,
                bodyText = message.content,
            )
        )
    }

    @Transaction
    suspend fun renameSessionWithFts(localId: String, newTitle: String, isCustomTitle: Boolean, updatedAtMs: Long) {
        updateTitle(localId, newTitle, isCustomTitle, updatedAtMs)
        deleteFtsForMessage(localId, "")
        val session = getSession(localId)
        insertFtsRow(
            ChatSearchFtsEntity(
                chatLocalId = localId,
                messageId = "",
                titleText = newTitle,
                bodyText = session?.projectName.orEmpty(),
            )
        )
    }

    @Transaction
    suspend fun deleteSessionWithFts(localId: String) {
        deleteFtsForChat(localId)
        deleteSessionById(localId)
    }

    @Transaction
    suspend fun forkSessionWithMessagesAndFts(
        forkedSession: ChatSessionEntity,
        copiedMessages: List<ChatMessageEntity>,
    ) {
        upsertSession(forkedSession)
        deleteFtsForMessage(forkedSession.localId, "")
        insertFtsRow(
            ChatSearchFtsEntity(
                chatLocalId = forkedSession.localId,
                messageId = "",
                titleText = forkedSession.title,
                bodyText = forkedSession.projectName.orEmpty(),
            )
        )
        for (msg in copiedMessages) {
            upsertMessage(msg)
            insertFtsRow(
                ChatSearchFtsEntity(
                    chatLocalId = msg.chatLocalId,
                    messageId = msg.id,
                    titleText = forkedSession.title,
                    bodyText = msg.content,
                )
            )
        }
    }
}

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY lastOpenedAtMs DESC, name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects ORDER BY lastOpenedAtMs DESC, name COLLATE NOCASE ASC")
    suspend fun getAll(): List<ProjectEntity>

    @Query("SELECT * FROM projects WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProjectEntity?

    @Query("SELECT * FROM projects WHERE slug = :slug LIMIT 1")
    suspend fun getBySlug(slug: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(project: ProjectEntity)

    @Query("UPDATE projects SET lastOpenedAtMs = :timestampMs WHERE id = :id")
    suspend fun touchLastOpened(id: String, timestampMs: Long)

    @Query("UPDATE projects SET name = :name, slug = :slug, hostRootPath = :hostRootPath, linuxGuestPath = :linuxGuestPath, languageHint = :languageHint WHERE id = :id")
    suspend fun updateProjectLocation(
        id: String,
        name: String,
        slug: String,
        hostRootPath: String,
        linuxGuestPath: String,
        languageHint: String,
    )

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ModelCatalogDao {
    // LIMIT protects against CursorWindow overflow (SQLiteBlobTooBigException) if a huge
    // upstream catalog ever lands in the table again. Ordering puts usable/free models first,
    // which is exactly what the UI surfaces, so a cap never hides an available model.
    @Query("SELECT * FROM cached_catalog_models ORDER BY usableNow DESC, isFree DESC, isConnected DESC, providerName COLLATE NOCASE ASC, modelName COLLATE NOCASE ASC LIMIT 2000")
    fun observeAllModels(): Flow<List<CachedCatalogModelEntity>>

    @Query("SELECT * FROM cached_catalog_models ORDER BY usableNow DESC, isFree DESC, isConnected DESC, providerName COLLATE NOCASE ASC, modelName COLLATE NOCASE ASC LIMIT 2000")
    suspend fun getAllModels(): List<CachedCatalogModelEntity>

    @Query("UPDATE cached_catalog_models SET isConnected = :connected, usableNow = :usableNow WHERE LOWER(providerId) = LOWER(:providerId)")
    suspend fun updateProviderUsability(providerId: String, connected: Boolean, usableNow: Boolean)

    @Query("DELETE FROM cached_catalog_models")
    suspend fun clearAllModels()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllModels(models: List<CachedCatalogModelEntity>)

    @Transaction
    suspend fun replaceCatalog(models: List<CachedCatalogModelEntity>) {
        clearAllModels()
        if (models.isNotEmpty()) {
            val deduped = models.distinctBy { it.compositeId.trim().lowercase() }
            deduped.chunked(250).forEach { chunk ->
                insertAllModels(chunk)
            }
        }
    }

    @Query("SELECT * FROM project_model_overrides")
    fun observeAllProjectOverrides(): Flow<List<ProjectModelOverrideEntity>>

    @Query("SELECT * FROM project_model_overrides WHERE projectId = :projectId LIMIT 1")
    suspend fun getProjectOverride(projectId: String): ProjectModelOverrideEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProjectOverride(override: ProjectModelOverrideEntity)

    @Query("DELETE FROM project_model_overrides WHERE projectId = :projectId")
    suspend fun deleteProjectOverride(projectId: String)

    @Query("DELETE FROM project_model_overrides")
    suspend fun clearAllProjectOverrides()
}

@Dao
interface McpServerDao {
    @Query("SELECT * FROM mcp_servers ORDER BY name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<McpServerEntity>>

    @Query("SELECT * FROM mcp_servers ORDER BY name COLLATE NOCASE ASC")
    suspend fun getAll(): List<McpServerEntity>

    @Query("SELECT * FROM mcp_servers WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): McpServerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(server: McpServerEntity)

    @Query("DELETE FROM mcp_servers WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM mcp_servers")
    suspend fun deleteAll()
}

@Dao
interface PluginDao {
    @Query("SELECT * FROM installed_plugins ORDER BY name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<InstalledPluginEntity>>

    @Query("SELECT * FROM installed_plugins ORDER BY name COLLATE NOCASE ASC")
    suspend fun getAll(): List<InstalledPluginEntity>

    @Query("SELECT * FROM installed_plugins WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): InstalledPluginEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(plugin: InstalledPluginEntity)

    @Query("DELETE FROM installed_plugins WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM installed_plugins")
    suspend fun deleteAll()
}

@Dao
interface AnnouncementDao {
    @Query("SELECT * FROM cached_announcements ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<CachedAnnouncementEntity>>

    @Query("SELECT * FROM cached_announcements ORDER BY createdAtMs DESC")
    suspend fun getAll(): List<CachedAnnouncementEntity>

    @Query("DELETE FROM cached_announcements")
    suspend fun clearAll()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(notices: List<CachedAnnouncementEntity>)

    @Transaction
    suspend fun replaceAll(notices: List<CachedAnnouncementEntity>) {
        clearAll()
        if (notices.isNotEmpty()) {
            insertAll(notices)
        }
    }
}

@Dao
interface InstallStageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: InstallStageRecordEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(records: List<InstallStageRecordEntity>)

    @Query("SELECT * FROM install_stage_records WHERE job_id = :jobId")
    suspend fun getStagesForJob(jobId: String): List<InstallStageRecordEntity>

    @Query("SELECT * FROM install_stage_records WHERE job_id = :jobId AND stage = :stage LIMIT 1")
    suspend fun getStage(jobId: String, stage: String): InstallStageRecordEntity?

    @Query(
        """
        SELECT job_id FROM install_stage_records
        WHERE pipeline = :pipeline AND distro_id = :distroId
        ORDER BY updated_at DESC
        LIMIT 1
        """
    )
    suspend fun getLatestJobId(pipeline: String, distroId: String): String?

    @Query("SELECT * FROM install_stage_records WHERE status = 'RUNNING'")
    suspend fun getAllRunningStages(): List<InstallStageRecordEntity>

    @Query(
        """
        UPDATE install_stage_records
        SET status = :status,
            attempt = :attempt,
            last_error = :lastError,
            bytes_done = :bytesDone,
            updated_at = :updatedAt
        WHERE job_id = :jobId AND stage = :stage
        """
    )
    suspend fun updateStage(
        jobId: String,
        stage: String,
        status: String,
        attempt: Int,
        lastError: String?,
        bytesDone: Long,
        updatedAt: Long,
    )

    @Query(
        """
        UPDATE install_stage_records
        SET bytes_done = :bytesDone, updated_at = :updatedAt
        WHERE job_id = :jobId AND stage = :stage
        """
    )
    suspend fun updateBytesDone(
        jobId: String,
        stage: String,
        bytesDone: Long,
        updatedAt: Long,
    )

    @Query(
        """
        UPDATE install_stage_records
        SET status = 'CANCELLED', last_error = :reason, updated_at = :updatedAt
        WHERE job_id = :jobId AND status IN ('PENDING', 'RUNNING')
        """
    )
    suspend fun cancelActiveStages(jobId: String, reason: String?, updatedAt: Long)

    @Query("DELETE FROM install_stage_records WHERE pipeline = :pipeline AND distro_id = :distroId")
    suspend fun deleteForPipelineAndDistro(pipeline: String, distroId: String)

    @Query("SELECT DISTINCT job_id FROM install_stage_records WHERE pipeline = :pipeline AND distro_id = :distroId")
    suspend fun getDistinctJobIds(pipeline: String, distroId: String): List<String>
}

@Dao
interface AutomationLogDao {
    @Query("SELECT * FROM automation_logs ORDER BY timestampMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<AutomationLogEntity>>

    @Query("SELECT * FROM automation_logs ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 200): List<AutomationLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: AutomationLogEntity)

    @Query("DELETE FROM automation_logs")
    suspend fun clearAll()
}



