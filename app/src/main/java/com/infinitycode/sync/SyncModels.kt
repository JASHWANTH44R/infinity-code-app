package com.infinitycode.sync

import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.PersistedInstallState
import java.security.MessageDigest

/**
 * Pure sync decisions and path building (no Android/Firebase imports) so conflict handling
 * and per-user scoping are unit-testable on the plain JVM.
 *
 * Cloud layout (per signed-in user, never cross-user):
 *  - settings:        users/{uid}/settings
 *  - project metadata: users/{uid}/projects/{projectId}
 *  - per-file meta:   users/{uid}/projects/{projectId}/fileMeta/{sha256hex(relativePath)}
 *  - project files:   users/{uid}/projects/{projectId}/files/{relativePath}  (Cloud Storage)
 *
 * Never synced: provider API keys (device Keystore only), the Linux rootfs, the OpenCode
 * installation, and chat history.
 */
enum class ProjectSyncStatus {
    SYNCED,
    SYNCING,
    NOT_SYNCED,
    ERROR,
}

/** A same-file conflict: changed on this device AND in the cloud since the last sync. */
data class SyncConflict(
    val projectId: String,
    val relativePath: String,
    val localUpdatedAtMs: Long,
    val remoteUpdatedAtMs: Long,
    val localSizeBytes: Long,
    val remoteSizeBytes: Long,
)

enum class SyncFileDecision {
    UPLOAD,
    DOWNLOAD,
    NO_OP,
    CONFLICT,
}

object SyncDecisions {
    /**
     * Decides one file's sync action from content hashes. [baselineHash] is the hash both
     * sides agreed on at the last successful sync (null when never synced).
     */
    fun decide(
        localHash: String?,
        remoteHash: String?,
        baselineHash: String?,
    ): SyncFileDecision = when {
        localHash == null && remoteHash == null -> SyncFileDecision.NO_OP
        localHash == null -> SyncFileDecision.DOWNLOAD
        remoteHash == null -> SyncFileDecision.UPLOAD
        localHash == remoteHash -> SyncFileDecision.NO_OP
        baselineHash != null && baselineHash == remoteHash -> SyncFileDecision.UPLOAD
        baselineHash != null && baselineHash == localHash -> SyncFileDecision.DOWNLOAD
        else -> SyncFileDecision.CONFLICT
    }
}

object SyncPaths {
    fun settingsDocument(uid: String): String = "users/$uid/settings"

    fun projectsCollection(uid: String): String = "users/$uid/projects"

    fun projectDocument(uid: String, projectId: String): String =
        "users/$uid/projects/$projectId"

    fun fileMetaCollection(uid: String, projectId: String): String =
        "users/$uid/projects/$projectId/fileMeta"

    fun fileMetaDocument(uid: String, projectId: String, relativePath: String): String =
        "${fileMetaCollection(uid, projectId)}/${metaId(relativePath)}"

    fun storageObject(uid: String, projectId: String, relativePath: String): String =
        "users/$uid/projects/$projectId/files/$relativePath"

    fun storageProjectPrefix(uid: String, projectId: String): String =
        "users/$uid/projects/$projectId/files"

    fun storageUserPrefix(uid: String): String = "users/$uid"

    /** Stable document id for a relative path (paths contain characters Firestore ids reject). */
    fun metaId(relativePath: String): String = sha256Hex(relativePath.toByteArray(Charsets.UTF_8))

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/**
 * The exact settings subset that syncs (spec scope): appearance/tooling preferences and the
 * default picker selection. Deliberately excludes serverPassword, workspace folder URIs,
 * distro/install state, chat ids, REA state, env vars and anything credential-shaped.
 */
data class SyncableSettings(
    val themeMode: String,
    val editorFontSizeSp: Int,
    val terminalFontSizeSp: Int,
    val hapticsEnabled: Boolean,
    val notificationsEnabled: Boolean,
    val announcementBannersEnabled: Boolean,
    val pushAnnouncementsEnabled: Boolean,
    val responseTimeoutSec: Int,
    val modelPickerProviderId: String,
    val defaultCatalogProviderId: String,
    val defaultCatalogModelId: String,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        KEY_THEME_MODE to themeMode,
        KEY_EDITOR_FONT_SIZE to editorFontSizeSp,
        KEY_TERMINAL_FONT_SIZE to terminalFontSizeSp,
        KEY_HAPTICS to hapticsEnabled,
        KEY_NOTIFICATIONS to notificationsEnabled,
        KEY_ANNOUNCEMENT_BANNERS to announcementBannersEnabled,
        KEY_PUSH_ANNOUNCEMENTS to pushAnnouncementsEnabled,
        KEY_RESPONSE_TIMEOUT to responseTimeoutSec,
        KEY_MODEL_PICKER_PROVIDER to modelPickerProviderId,
        KEY_DEFAULT_CATALOG_PROVIDER to defaultCatalogProviderId,
        KEY_DEFAULT_CATALOG_MODEL to defaultCatalogModelId,
    )

    companion object {
        const val KEY_THEME_MODE = "themeMode"
        const val KEY_EDITOR_FONT_SIZE = "editorFontSizeSp"
        const val KEY_TERMINAL_FONT_SIZE = "terminalFontSizeSp"
        const val KEY_HAPTICS = "hapticsEnabled"
        const val KEY_NOTIFICATIONS = "notificationsEnabled"
        const val KEY_ANNOUNCEMENT_BANNERS = "announcementBannersEnabled"
        const val KEY_PUSH_ANNOUNCEMENTS = "pushAnnouncementsEnabled"
        const val KEY_RESPONSE_TIMEOUT = "responseTimeoutSec"
        const val KEY_MODEL_PICKER_PROVIDER = "modelPickerProviderId"
        const val KEY_DEFAULT_CATALOG_PROVIDER = "defaultCatalogProviderId"
        const val KEY_DEFAULT_CATALOG_MODEL = "defaultCatalogModelId"

        fun from(state: PersistedInstallState): SyncableSettings = SyncableSettings(
            themeMode = state.themeMode.name,
            editorFontSizeSp = state.editorFontSizeSp,
            terminalFontSizeSp = state.terminalFontSizeSp,
            hapticsEnabled = state.hapticsEnabled,
            notificationsEnabled = state.notificationsEnabled,
            announcementBannersEnabled = state.announcementBannersEnabled,
            pushAnnouncementsEnabled = state.pushAnnouncementsEnabled,
            responseTimeoutSec = state.responseTimeoutSec,
            modelPickerProviderId = state.modelPickerProviderId,
            defaultCatalogProviderId = state.defaultCatalogProviderId,
            defaultCatalogModelId = state.defaultCatalogModelId,
        )

        /** Tolerant parse of a Firestore document map ( numbers may arrive as Long/Double). */
        fun fromMap(map: Map<String, Any?>): SyncableSettings? {
            if (map.isEmpty()) return null
            fun str(key: String, fallback: String = ""): String =
                (map[key] as? String) ?: fallback
            fun bool(key: String, fallback: Boolean): Boolean =
                (map[key] as? Boolean) ?: fallback
            fun int(key: String, fallback: Int): Int = when (val v = map[key]) {
                is Int -> v
                is Long -> v.toInt()
                is Double -> v.toInt()
                is Number -> v.toInt()
                else -> fallback
            }
            val theme = str(KEY_THEME_MODE).takeIf { it.isNotBlank() }
                ?: AppThemeMode.SYSTEM.name
            return SyncableSettings(
                themeMode = theme,
                editorFontSizeSp = int(KEY_EDITOR_FONT_SIZE, 14),
                terminalFontSizeSp = int(KEY_TERMINAL_FONT_SIZE, 12),
                hapticsEnabled = bool(KEY_HAPTICS, true),
                notificationsEnabled = bool(KEY_NOTIFICATIONS, true),
                announcementBannersEnabled = bool(KEY_ANNOUNCEMENT_BANNERS, true),
                pushAnnouncementsEnabled = bool(KEY_PUSH_ANNOUNCEMENTS, false),
                responseTimeoutSec = int(KEY_RESPONSE_TIMEOUT, 90),
                modelPickerProviderId = str(KEY_MODEL_PICKER_PROVIDER),
                defaultCatalogProviderId = str(KEY_DEFAULT_CATALOG_PROVIDER),
                defaultCatalogModelId = str(KEY_DEFAULT_CATALOG_MODEL),
            )
        }
    }
}
