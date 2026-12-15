package com.infinitycode.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProviderConfigEntity::class,
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        ChatSearchFtsEntity::class,
        ProjectEntity::class,
        CachedCatalogModelEntity::class,
        ProjectModelOverrideEntity::class,
        McpServerEntity::class,
        InstalledPluginEntity::class,
        CachedAnnouncementEntity::class,
        InstallStageRecordEntity::class,
    ],
    version = 12,
    exportSchema = false,
)
abstract class InfinityDatabase : RoomDatabase() {
    abstract fun providerDao(): ProviderDao
    abstract fun chatDao(): ChatDao
    abstract fun projectDao(): ProjectDao
    abstract fun modelCatalogDao(): ModelCatalogDao
    abstract fun mcpServerDao(): McpServerDao
    abstract fun pluginDao(): PluginDao
    abstract fun announcementDao(): AnnouncementDao
    abstract fun installStageDao(): InstallStageDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `projects` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `slug` TEXT NOT NULL,
                        `hostRootPath` TEXT NOT NULL,
                        `linuxGuestPath` TEXT NOT NULL,
                        `languageHint` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL,
                        `lastOpenedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_projects_slug` ON `projects` (`slug`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_projects_lastOpenedAtMs` ON `projects` (`lastOpenedAtMs`)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_catalog_models` (
                        `compositeId` TEXT NOT NULL,
                        `providerId` TEXT NOT NULL,
                        `providerName` TEXT NOT NULL,
                        `modelId` TEXT NOT NULL,
                        `modelName` TEXT NOT NULL,
                        `isFree` INTEGER NOT NULL,
                        `isConnected` INTEGER NOT NULL,
                        `requiresApiKey` INTEGER NOT NULL,
                        `contextWindow` INTEGER,
                        `maxOutputTokens` INTEGER,
                        `costInputPerMillion` REAL,
                        `costOutputPerMillion` REAL,
                        `supportsReasoning` INTEGER,
                        `supportsTools` INTEGER,
                        `supportsVision` INTEGER,
                        `status` TEXT,
                        `fetchedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`compositeId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cached_catalog_models_providerId` ON `cached_catalog_models` (`providerId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cached_catalog_models_isFree` ON `cached_catalog_models` (`isFree`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `project_model_overrides` (
                        `projectId` TEXT NOT NULL,
                        `openCodeProviderId` TEXT NOT NULL,
                        `modelId` TEXT NOT NULL,
                        `savedProviderConfigId` TEXT,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`projectId`)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mcp_servers` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `transportId` TEXT NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `command` TEXT NOT NULL,
                        `argsJson` TEXT NOT NULL,
                        `encryptedEnvJson` TEXT NOT NULL,
                        `envKeysHint` TEXT NOT NULL,
                        `endpointUrl` TEXT NOT NULL,
                        `consentApproved` INTEGER NOT NULL,
                        `serverPermissionId` TEXT NOT NULL,
                        `toolPermissionsJson` TEXT NOT NULL,
                        `lastStatus` TEXT NOT NULL,
                        `lastToolsJson` TEXT NOT NULL,
                        `lastLogs` TEXT NOT NULL,
                        `lastCheckedAtMs` INTEGER NOT NULL,
                        `createdAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `installed_plugins` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `publisher` TEXT NOT NULL,
                        `version` TEXT NOT NULL,
                        `compatibility` TEXT NOT NULL,
                        `sourceUrl` TEXT NOT NULL,
                        `manifestSha256` TEXT NOT NULL,
                        `packageSha256` TEXT NOT NULL,
                        `requestedPermissionsJson` TEXT NOT NULL,
                        `approvedPermissionsJson` TEXT NOT NULL,
                        `configJson` TEXT NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `installPath` TEXT NOT NULL,
                        `installedAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Add provider sync status columns (Item 9)
                db.execSQL("ALTER TABLE `providers` ADD COLUMN `syncPending` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `providers` ADD COLUMN `lastSyncError` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `providers` ADD COLUMN `lastSyncedAtMs` INTEGER NOT NULL DEFAULT 0")

                // 2. Deduplicate existing providers (Item 3), keeping the newest key and preserving isDefault.
                data class RawProviderRow(
                    val id: String,
                    val name: String,
                    val providerTypeId: String,
                    val openCodeProviderId: String,
                    val encryptedApiKey: String,
                    val maskedKeyHint: String,
                    val baseUrl: String,
                    val isDefault: Int,
                    val updatedAtMs: Long,
                )

                val rows = mutableListOf<RawProviderRow>()
                db.query(
                    """
                    SELECT id, name, providerTypeId, openCodeProviderId, encryptedApiKey,
                           maskedKeyHint, baseUrl, isDefault, updatedAtMs
                    FROM providers
                    ORDER BY updatedAtMs DESC
                    """.trimIndent()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        rows.add(
                            RawProviderRow(
                                id = cursor.getString(0),
                                name = cursor.getString(1).orEmpty(),
                                providerTypeId = cursor.getString(2).orEmpty(),
                                openCodeProviderId = cursor.getString(3).orEmpty(),
                                encryptedApiKey = cursor.getString(4).orEmpty(),
                                maskedKeyHint = cursor.getString(5).orEmpty(),
                                baseUrl = cursor.getString(6).orEmpty(),
                                isDefault = cursor.getInt(7),
                                updatedAtMs = cursor.getLong(8),
                            )
                        )
                    }
                }

                if (rows.size <= 1) return

                fun normalizeUrl(raw: String): String = raw.trim().trimEnd('/').lowercase()
                fun normalizeName(raw: String): String = raw.trim().lowercase()

                // Partition into duplicate clusters:
                // - Built-in providers: same providerTypeId
                // - Custom providers: same normalized name OR same non-blank normalized baseUrl OR same openCodeProviderId
                val clusters = mutableListOf<MutableList<RawProviderRow>>()
                for (row in rows) {
                    val isCustom = row.providerTypeId.equals(ProviderType.CUSTOM_OPENAI_COMPATIBLE.id, ignoreCase = true)
                    val matchCluster = clusters.firstOrNull { cluster ->
                        cluster.any { existing ->
                            if (!isCustom) {
                                existing.providerTypeId.equals(row.providerTypeId, ignoreCase = true)
                            } else {
                                existing.providerTypeId.equals(ProviderType.CUSTOM_OPENAI_COMPATIBLE.id, ignoreCase = true) && (
                                    (normalizeName(existing.name).isNotEmpty() && normalizeName(existing.name) == normalizeName(row.name)) ||
                                        (normalizeUrl(existing.baseUrl).isNotEmpty() && normalizeUrl(existing.baseUrl) == normalizeUrl(row.baseUrl)) ||
                                        (existing.openCodeProviderId.isNotBlank() && existing.openCodeProviderId.equals(row.openCodeProviderId, ignoreCase = true))
                                    )
                            }
                        }
                    }
                    if (matchCluster != null) {
                        matchCluster.add(row)
                    } else {
                        clusters.add(mutableListOf(row))
                    }
                }

                for (cluster in clusters) {
                    if (cluster.size <= 1) continue
                    // Cluster is already ordered by updatedAtMs DESC; first row is the newest survivor.
                    val survivor = cluster.first()
                    val preserveDefault = if (cluster.any { it.isDefault == 1 }) 1 else 0
                    val newestKeyRow = cluster.firstOrNull { it.encryptedApiKey.isNotBlank() } ?: survivor

                    db.execSQL(
                        """
                        UPDATE providers
                        SET encryptedApiKey = ?, maskedKeyHint = ?, isDefault = ?
                        WHERE id = ?
                        """.trimIndent(),
                        arrayOf<Any>(
                            newestKeyRow.encryptedApiKey,
                            newestKeyRow.maskedKeyHint,
                            preserveDefault,
                            survivor.id,
                        ),
                    )
                    for (dup in cluster.drop(1)) {
                        db.execSQL("DELETE FROM providers WHERE id = ?", arrayOf<Any>(dup.id))
                    }
                }
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_announcements` (
                        `id` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `message` TEXT NOT NULL,
                        `startsAtMs` INTEGER,
                        `endsAtMs` INTEGER,
                        `blocking` INTEGER NOT NULL,
                        `minVersion` TEXT,
                        `createdAtMs` INTEGER NOT NULL,
                        `fetchedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cached_announcements_createdAtMs` ON `cached_announcements` (`createdAtMs`)")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `install_stage_records` (
                        `job_id` TEXT NOT NULL,
                        `pipeline` TEXT NOT NULL,
                        `distro_id` TEXT NOT NULL,
                        `stage` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `attempt` INTEGER NOT NULL,
                        `last_error` TEXT,
                        `bytes_done` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`job_id`, `stage`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_install_stage_records_pipeline_distro_id_updated_at` " +
                        "ON `install_stage_records` (`pipeline`, `distro_id`, `updated_at`)"
                )
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `cached_catalog_models` ADD COLUMN `usableNow` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "UPDATE `cached_catalog_models` SET `usableNow` = CASE " +
                        "WHEN `isConnected` = 1 OR LOWER(`providerId`) = 'opencode' THEN 1 ELSE 0 END"
                )
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `reasoningText` TEXT")
                db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `reasoningDurationMs` INTEGER")
                db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `agentLabel` TEXT")
                db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `inputTokens` INTEGER")
                db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `outputTokens` INTEGER")
                db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `reasoningTokens` INTEGER")
                db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `cacheReadTokens` INTEGER")
                db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `costUsd` REAL")
                db.execSQL("ALTER TABLE `cached_catalog_models` ADD COLUMN `variantsCsv` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `chat_sessions` ADD COLUMN `automationEnabled` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `automation_logs` (
                        `id` TEXT NOT NULL,
                        `timestampMs` INTEGER NOT NULL,
                        `chatLocalId` TEXT,
                        `toolName` TEXT NOT NULL,
                        `targetPackage` TEXT NOT NULL,
                        `outcome` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `typedTextRaw` TEXT,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_automation_logs_timestampMs` ON `automation_logs` (`timestampMs`)"
                )
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `chat_sessions` ADD COLUMN `reasoningVariant` TEXT")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `chat_messages` ADD COLUMN `toolsJson` TEXT")
            }
        }

        /** Drops the removed phone-automation feature's column and audit-log table. */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                try {
                    db.execSQL("ALTER TABLE `chat_sessions` DROP COLUMN `automationEnabled`")
                } catch (e: Exception) {
                    // SQLite < 3.35 (older Android): rebuild the table without the column.
                    db.execSQL("PRAGMA legacy_alter_table = ON")
                    db.execSQL("ALTER TABLE `chat_sessions` RENAME TO `chat_sessions_old`")
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `chat_sessions` (
                            `localId` TEXT NOT NULL,
                            `openCodeSessionId` TEXT,
                            `title` TEXT NOT NULL,
                            `isCustomTitle` INTEGER NOT NULL,
                            `projectName` TEXT,
                            `projectPath` TEXT,
                            `providerId` TEXT,
                            `modelId` TEXT,
                            `reasoningVariant` TEXT,
                            `isArchived` INTEGER NOT NULL,
                            `lastPreview` TEXT NOT NULL,
                            `createdAtMs` INTEGER NOT NULL,
                            `updatedAtMs` INTEGER NOT NULL,
                            PRIMARY KEY(`localId`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `chat_sessions` (`localId`, `openCodeSessionId`, `title`, `isCustomTitle`,
                            `projectName`, `projectPath`, `providerId`, `modelId`, `reasoningVariant`,
                            `isArchived`, `lastPreview`, `createdAtMs`, `updatedAtMs`)
                        SELECT `localId`, `openCodeSessionId`, `title`, `isCustomTitle`,
                            `projectName`, `projectPath`, `providerId`, `modelId`, `reasoningVariant`,
                            `isArchived`, `lastPreview`, `createdAtMs`, `updatedAtMs`
                        FROM `chat_sessions_old`
                        """.trimIndent()
                    )
                    db.execSQL("DROP TABLE `chat_sessions_old`")
                    db.execSQL("PRAGMA legacy_alter_table = OFF")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_sessions_updatedAtMs` ON `chat_sessions` (`updatedAtMs`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_sessions_isArchived_updatedAtMs` ON `chat_sessions` (`isArchived`, `updatedAtMs`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_sessions_projectName` ON `chat_sessions` (`projectName`)")
                }
                db.execSQL("DROP TABLE IF EXISTS `automation_logs`")
            }
        }

        @Volatile
        private var INSTANCE: InfinityDatabase? = null

        fun getInstance(context: Context): InfinityDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    InfinityDatabase::class.java,
                    "infinity_code.db",
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8,
                        MIGRATION_8_9,
                        MIGRATION_9_10,
                        MIGRATION_10_11,
                        MIGRATION_11_12,
                    )
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
