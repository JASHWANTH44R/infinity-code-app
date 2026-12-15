package com.infinitycode.data.checkpoint

import android.content.Context
import com.infinitycode.engine.ProotRunner
import com.infinitycode.model.LinuxDistro
import com.infinitycode.service.EnvironmentCoordinator
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Metadata for one project checkpoint (host-side JSON; snapshot bytes live in the guest). */
data class CheckpointMeta(
    val id: String,
    val chatLocalId: String,
    val projectGuestPath: String,
    val guestSnapshotPath: String,
    val createdAtMs: Long,
    val promptPreview: String = "",
    val userMessageId: String? = null,
    val isPreRestore: Boolean = false,
)

/** What a restore would change, from a guest `diff -qr` of snapshot vs. current project. */
data class CheckpointPreviewData(
    val checkpointId: String,
    val modified: List<String> = emptyList(),
    /** In the checkpoint but gone now — restore recreates them. */
    val deleted: List<String> = emptyList(),
    /** Created after the checkpoint — restore removes them. */
    val recreated: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
)

/**
 * Project checkpoints, following AntiGem: a hidden copy of the project is taken in the
 * guest right before a chat message is dispatched, and can be restored (with a preview
 * and a pre-restore safety copy) from the chat's checkpoint list. Metadata lives on the
 * host under `files/checkpoints/<chatId>/`; snapshot bytes under
 * `/root/.infinity-checkpoints/<chatId>/<id>` in the guest. Caps mirror AntiGem's
 * defaults: skip projects over 500 MB, keep at most 100 checkpoints per chat.
 */
class ProjectCheckpointManager(
    private val context: Context,
    private val proot: ProotRunner,
) {

    private fun metaDir(chatLocalId: String): File =
        File(context.filesDir, "checkpoints/$chatLocalId").apply { mkdirs() }

    private fun metaFile(meta: CheckpointMeta): File = File(metaDir(meta.chatLocalId), "${meta.id}.json")

    internal fun writeMeta(meta: CheckpointMeta) {
        runCatching { metaFile(meta).writeText(serializeCheckpointMeta(meta)) }
    }

    internal fun listMetas(chatLocalId: String): List<CheckpointMeta> =
        metaDir(chatLocalId).listFiles()
            ?.filter { it.name.endsWith(".json") }
            ?.mapNotNull { f -> runCatching { parseCheckpointMeta(f.readText()) }.getOrNull() }
            ?.sortedByDescending { it.createdAtMs }
            .orEmpty()

    suspend fun list(chatLocalId: String): List<CheckpointMeta> = withContext(Dispatchers.IO) {
        listMetas(chatLocalId)
    }

    /**
     * Copies [projectGuestPath] into the guest snapshot area and records metadata.
     * Returns null (and logs) when the project is missing, too large, or the copy fails —
     * a failed checkpoint must never block the message.
     */
    suspend fun createBeforeTurn(
        distro: LinuxDistro,
        chatLocalId: String,
        projectGuestPath: String,
        promptPreview: String,
        userMessageId: String? = null,
        isPreRestore: Boolean = false,
    ): CheckpointMeta? = withContext(Dispatchers.IO) {
        runCatching {
            val project = projectGuestPath.trim().trimEnd('/')
            if (project.isBlank() || project == "/") return@runCatching null
            val id = "cp_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
            val snapshot = "$GUEST_ROOT/$chatLocalId/$id"
            val preview = promptPreview.replace('\n', ' ').trim().take(140)
            val script = buildString {
                append("size_mb=\$(du -sm '$project' 2>/dev/null | cut -f1); ")
                append("if [ -n \"\$size_mb\" ] && [ \"\$size_mb\" -gt $MAX_PROJECT_MB ]; then echo SKIP_TOO_LARGE; exit 3; fi; ")
                append("test -d '$project' || { echo NO_PROJECT; exit 4; }; ")
                append("mkdir -p '$snapshot' && ")
                append("tar --exclude=node_modules --exclude=.git --exclude=target --exclude=build --exclude=dist --exclude=.gradle -cf - -C '$project' . 2>/dev/null | tar -xf - -C '$snapshot'")
            }
            val result = proot.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", script),
                timeoutSeconds = 180L,
            )
            if (result.exitCode != 0) {
                EnvironmentCoordinator.appendLog(
                    "CHECKPOINT",
                    "Snapshot skipped (exit ${result.exitCode}): ${result.output.takeLast(200)}",
                )
                return@runCatching null
            }
            val meta = CheckpointMeta(
                id = id,
                chatLocalId = chatLocalId,
                projectGuestPath = project,
                guestSnapshotPath = snapshot,
                createdAtMs = System.currentTimeMillis(),
                promptPreview = preview,
                userMessageId = userMessageId,
                isPreRestore = isPreRestore,
            )
            writeMeta(meta)
            pruneOldest(distro, chatLocalId)
            EnvironmentCoordinator.appendLog("CHECKPOINT", "Created ${meta.id} for ${project.takeLast(40)}")
            meta
        }.getOrNull()
    }

    /** Diffs the snapshot against the current project (best effort; GNU diff excludes first). */
    suspend fun preview(distro: LinuxDistro, meta: CheckpointMeta): CheckpointPreviewData =
        withContext(Dispatchers.IO) {
            val excludes = EXCLUDE_DIRS.joinToString(" ") { "--exclude=$it" }
            val script =
                "diff -qr $excludes '${meta.guestSnapshotPath}' '${meta.projectGuestPath}' 2>/dev/null | head -300; true"
            val result = runCatching {
                proot.runCommand(distro = distro, guestCommand = listOf("/bin/sh", "-c", script), timeoutSeconds = 120L)
            }.getOrNull()
            if (result == null) {
                CheckpointPreviewData(
                    checkpointId = meta.id,
                    warnings = listOf("Could not compare with the current project (guest unavailable)."),
                )
            } else {
                parseCheckpointDiff(
                    checkpointId = meta.id,
                    lines = result.output.lines(),
                    snapshotPath = meta.guestSnapshotPath,
                    projectPath = meta.projectGuestPath,
                )
            }
        }

    /**
     * Restores the snapshot over the project. A pre-restore checkpoint is taken first so
     * the restore itself can be undone. Returns the pre-restore checkpoint id on success.
     */
    suspend fun restore(distro: LinuxDistro, meta: CheckpointMeta): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val project = meta.projectGuestPath.trim().trimEnd('/')
            require(project.isNotBlank() && project != "/") { "Unsafe project path" }
            val safety = createBeforeTurn(
                distro = distro,
                chatLocalId = meta.chatLocalId,
                projectGuestPath = project,
                promptPreview = "Before restoring checkpoint",
                userMessageId = null,
                isPreRestore = true,
            )
            val script = buildString {
                append("test -d '${meta.guestSnapshotPath}' || { echo NO_SNAPSHOT; exit 4; }; ")
                append("mkdir -p '$project' && find '$project' -mindepth 1 -delete && ")
                append("tar -cf - -C '${meta.guestSnapshotPath}' . | tar -xf - -C '$project'")
            }
            val result = proot.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", script),
                timeoutSeconds = 300L,
            )
            check(result.exitCode == 0) { "Restore failed (exit ${result.exitCode}): ${result.output.takeLast(200)}" }
            EnvironmentCoordinator.appendLog("CHECKPOINT", "Restored ${meta.id} into ${project.takeLast(40)}")
            safety?.id.orEmpty()
        }
    }

    suspend fun delete(distro: LinuxDistro, meta: CheckpointMeta) {
        withContext(Dispatchers.IO) {
            runCatching {
                proot.runCommand(
                    distro = distro,
                    guestCommand = listOf("/bin/sh", "-c", "rm -rf '${meta.guestSnapshotPath}'"),
                    timeoutSeconds = 120L,
                )
            }
            runCatching { metaFile(meta).delete() }
        }
    }

    private suspend fun pruneOldest(distro: LinuxDistro, chatLocalId: String) {
        val all = listMetas(chatLocalId)
        if (all.size <= MAX_PER_CHAT) return
        all.drop(MAX_PER_CHAT).forEach { stale ->
            runCatching {
                proot.runCommand(
                    distro = distro,
                    guestCommand = listOf("/bin/sh", "-c", "rm -rf '${stale.guestSnapshotPath}'"),
                    timeoutSeconds = 120L,
                )
            }
            runCatching { metaFile(stale).delete() }
        }
    }

    companion object {
        const val GUEST_ROOT = "/root/.infinity-checkpoints"
        const val MAX_PROJECT_MB = 500
        const val MAX_PER_CHAT = 100
        val EXCLUDE_DIRS = listOf("node_modules", ".git", "target", "build", "dist", ".gradle")
    }
}

internal fun serializeCheckpointMeta(meta: CheckpointMeta): String = JSONObject().apply {
    put("id", meta.id)
    put("chatLocalId", meta.chatLocalId)
    put("projectGuestPath", meta.projectGuestPath)
    put("guestSnapshotPath", meta.guestSnapshotPath)
    put("createdAtMs", meta.createdAtMs)
    put("promptPreview", meta.promptPreview)
    put("userMessageId", meta.userMessageId ?: JSONObject.NULL)
    put("isPreRestore", meta.isPreRestore)
}.toString()

internal fun parseCheckpointMeta(json: String): CheckpointMeta {
    val o = JSONObject(json)
    return CheckpointMeta(
        id = o.optString("id", ""),
        chatLocalId = o.optString("chatLocalId", ""),
        projectGuestPath = o.optString("projectGuestPath", ""),
        guestSnapshotPath = o.optString("guestSnapshotPath", ""),
        createdAtMs = o.optLong("createdAtMs", 0L),
        promptPreview = o.optString("promptPreview", ""),
        userMessageId = if (o.isNull("userMessageId")) null else o.optString("userMessageId", "").ifBlank { null },
        isPreRestore = o.optBoolean("isPreRestore", false),
    )
}

/** Classifies GNU `diff -qr` output lines into modified / deleted-since / recreated-since paths. */
internal fun parseCheckpointDiff(
    checkpointId: String,
    lines: List<String>,
    snapshotPath: String,
    projectPath: String,
): CheckpointPreviewData {
    val modified = mutableListOf<String>()
    val deleted = mutableListOf<String>()
    val recreated = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    for (line in lines) {
        val trimmed = line.trim()
        when {
            (trimmed.startsWith("Files ") || trimmed.startsWith("Binary files ")) &&
                trimmed.contains(" and ") && trimmed.endsWith(" differ") -> {
                val left = trimmed.removePrefix("Files ").removePrefix("Binary files ")
                    .substringBefore(" and ").trim()
                val rel = left.removePrefix(snapshotPath.trimEnd('/')).removePrefix(projectPath.trimEnd('/'))
                    .trimStart('/')
                if (rel.isNotBlank()) modified += rel
            }
            trimmed.startsWith("Only in ") -> {
                val rest = trimmed.removePrefix("Only in ").trim()
                val dir = rest.substringBefore(":").trim()
                val name = rest.substringAfter(":", "").trim()
                val rel = dir.removePrefix(snapshotPath.trimEnd('/')).removePrefix(projectPath.trimEnd('/'))
                    .trimStart('/')
                val path = if (rel.isBlank()) name else "$rel/$name"
                if (path.isBlank()) continue
                if (dir.startsWith(snapshotPath)) deleted += path else recreated += path
            }
            trimmed.isNotBlank() -> warnings += trimmed.take(160)
        }
    }
    return CheckpointPreviewData(
        checkpointId = checkpointId,
        modified = modified,
        deleted = deleted,
        recreated = recreated,
        warnings = warnings.take(5),
    )
}
