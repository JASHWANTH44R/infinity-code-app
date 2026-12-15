package com.infinitycode.rea

import java.io.File
import org.json.JSONObject

/** Exact repository coordinates used to download every file of a pinned skill. */
data class ReaSkillSource(
    val sourceUrl: String,
    val rawBaseUrl: String,
    val commit: String,
    val folder: String = "",
) {
    fun fileUrl(relativePath: String): String {
        val base = rawBaseUrl.trimEnd('/')
        val prefix = folder.trim('/').let { if (it.isEmpty()) "" else "$it/" }
        return "$base/$commit/$prefix$relativePath"
    }

    fun htmlUrl(): String =
        sourceUrl.trimEnd('/') + "/tree/$commit" + folder.trim('/').let { if (it.isEmpty()) "" else "/$it" }

    companion object {
        fun rea(): ReaSkillSource = ReaSkillSource(
            sourceUrl = ReaPinned.reaSkill.sourceUrl,
            rawBaseUrl = ReaPinned.reaSkill.rawBaseUrl,
            commit = ReaPinned.reaSkill.commit,
            folder = ReaPinned.reaSkill.folder,
        )
    }
}

data class ReaSkillInstall(
    val id: String,
    val filesWritten: Int,
    val installDir: File,
    val sourceRecorded: Boolean,
    val wasDisabled: Boolean,
)

class ReaSkillException(message: String) : Exception(message)

/**
 * Installs one skill into the OpenCode skills directory. Mirrors [com.infinitycode.engine.SkillRepository]
 * safety: safe relative paths, file/total size caps, exact SHA-256 per file and a source record.
 *
 * Files are staged under a hidden sibling folder, checked, and only then swapped in. Any failure
 * deletes the staging folder and leaves the previous skill version untouched. OpenCode's on/off
 * policy lives in `opencode.json`, not in the skill folder: a skill that was off is disabled again
 * before the swap, so re-running an update never turns it back on.
 */
class ReaSkillInstaller(
    private val skillsRoot: File,
    private val fetch: (String) -> ByteArray,
) {

    fun install(
        packageSpec: SkillPackage,
        source: ReaSkillSource,
        inlineFiles: Map<String, ByteArray> = emptyMap(),
        isDisabled: (String) -> Boolean = { false },
        disable: (String) -> Unit = {},
    ): Result<ReaSkillInstall> = runCatching {
        val validation = SkillSafety.validate(packageSpec)
        if (!validation.valid) {
            throw ReaSkillException("Skill package rejected: ${validation.errors.first()}")
        }
        if (!ReaFileSafety.isSafeName(packageSpec.id)) {
            throw ReaSkillException("Rejected an unsafe skill id: ${packageSpec.id}")
        }
        if (source.folder.isNotBlank() && !ReaFileSafety.isSafeRelativePath(source.folder)) {
            throw ReaSkillException("Rejected an unsafe skill source folder.")
        }
        if (!skillsRoot.exists() && !skillsRoot.mkdirs()) {
            throw ReaSkillException("Could not create the skills folder.")
        }

        val target = File(skillsRoot, packageSpec.id)
        val staging = File(skillsRoot, ".staging-${packageSpec.id}-${System.nanoTime()}")
        if (!staging.mkdirs()) throw ReaSkillException("Could not create the skill staging folder.")
        val wasDisabled = runCatching { isDisabled(packageSpec.id) }.getOrDefault(false)

        try {
            var total = 0L
            packageSpec.files.forEach { file ->
                if (!ReaFileSafety.isSafeRelativePath(file.relativePath)) {
                    throw ReaSkillException("Rejected an unsafe skill path: ${file.relativePath}")
                }
                val bytes = inlineFiles[file.relativePath] ?: fetch(source.fileUrl(file.relativePath))
                if (bytes.size > SkillSafety.MAX_FILE_BYTES) {
                    throw ReaSkillException(
                        "Skill file ${file.relativePath} is larger than the 1 MiB limit.",
                    )
                }
                total += bytes.size
                if (total > SkillSafety.MAX_TOTAL_BYTES) {
                    throw ReaSkillException("Skill download is larger than the 8 MiB limit.")
                }
                val verdict = ReaFileSafety.verifyHash(file.sha256, ReaHashing.sha256(bytes))
                if (verdict == ReaFileSafety.HashVerdict.MISMATCH) {
                    throw ReaSkillException(
                        "Checksum mismatch for ${file.relativePath}; the download was deleted.",
                    )
                }
                val out = File(staging, file.relativePath)
                val rootPath = staging.canonicalPath + File.separator
                if (!out.canonicalPath.startsWith(rootPath)) {
                    throw ReaSkillException("Rejected an unsafe skill path: ${file.relativePath}")
                }
                out.parentFile?.mkdirs()
                out.writeBytes(bytes)
            }
            if (!File(staging, "SKILL.md").isFile) {
                throw ReaSkillException("The skill has no SKILL.md.")
            }
            File(staging, SOURCE_FILE).writeText(sourceRecord(packageSpec, source))

            if (wasDisabled) {
                runCatching { disable(packageSpec.id) }.getOrElse { error ->
                    throw ReaSkillException(
                        "Could not keep the skill turned off: ${error.message ?: "unknown error"}",
                    )
                }
            }

            val backup = File(skillsRoot, ".backup-${packageSpec.id}-${System.nanoTime()}")
            if (target.exists()) {
                if (!target.renameTo(backup)) {
                    throw ReaSkillException("Could not replace the previous skill version.")
                }
            }
            if (!staging.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target)
                throw ReaSkillException("Could not move the skill into place.")
            }
            backup.deleteRecursively()

            ReaSkillInstall(
                id = packageSpec.id,
                filesWritten = packageSpec.files.size,
                installDir = target,
                sourceRecorded = true,
                wasDisabled = wasDisabled,
            )
        } catch (error: Throwable) {
            staging.deleteRecursively()
            throw error
        }
    }

    private fun sourceRecord(packageSpec: SkillPackage, source: ReaSkillSource): String = JSONObject()
        .put("source", packageSpec.sourceUrl)
        .put("html_url", source.htmlUrl())
        .put("commit", packageSpec.commit)
        .put("folder", packageSpec.folder)
        .put("managed_by", MANAGED_BY)
        .toString()

    companion object {
        const val SOURCE_FILE = ".infinity-source.json"
        const val MANAGED_BY = "infinity-rea"
    }
}
