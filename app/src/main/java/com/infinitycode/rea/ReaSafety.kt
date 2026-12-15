package com.infinitycode.rea

/** Download/install safety rules, REA family selection, doctor parsing and skill validation. */

data class ReaFileEntry(
    val name: String,
    val sizeBytes: Long,
    val sha256: String,
)

data class FileListValidation(val valid: Boolean, val errors: List<String>)

object ReaFileSafety {
    const val MAX_FILES = 64
    const val MAX_FILE_BYTES = 256L * 1024L * 1024L
    const val MAX_TOTAL_BYTES = 1024L * 1024L * 1024L
    private val nameRegex = Regex("^[A-Za-z0-9._-]{1,128}$")
    private val sha256Regex = Regex("^[a-fA-F0-9]{64}$")

    /** Letters, digits, dot, dash, underscore only; no separators or traversal. */
    fun isSafeName(name: String): Boolean =
        name.isNotBlank() && name != "." && name != ".." && nameRegex.matches(name) && !name.contains("..")

    fun isSafeRelativePath(path: String): Boolean {
        if (path.isBlank() || path.startsWith("/") || path.contains('\\')) return false
        return path.split('/').all { isSafeName(it) }
    }

    fun isSha256(value: String): Boolean = sha256Regex.matches(value)

    fun validateFileList(files: List<ReaFileEntry>): FileListValidation {
        val errors = mutableListOf<String>()
        if (files.isEmpty()) errors += "file list is empty"
        if (files.size > MAX_FILES) errors += "too many files"
        var total = 0L
        files.forEach { file ->
            if (!isSafeRelativePath(file.name)) errors += "unsafe file name: ${file.name}"
            if (file.sizeBytes <= 0L) errors += "empty file size: ${file.name}"
            if (file.sizeBytes > MAX_FILE_BYTES) errors += "file too large: ${file.name}"
            if (!isSha256(file.sha256)) errors += "bad sha256: ${file.name}"
            total += file.sizeBytes
        }
        if (total > MAX_TOTAL_BYTES) errors += "file list too large"
        return FileListValidation(errors.isEmpty(), errors)
    }

    enum class HashVerdict { MATCH, MISMATCH }

    /** Pure comparison; on MISMATCH the caller must delete the downloaded file. */
    fun verifyHash(expectedSha256: String, actualSha256: String): HashVerdict =
        if (expectedSha256.equals(actualSha256, ignoreCase = true) && isSha256(expectedSha256)) {
            HashVerdict.MATCH
        } else {
            HashVerdict.MISMATCH
        }

    /** Verifies a download; on mismatch deletes it (via [delete]) and returns MISMATCH. */
    fun verifyAndDelete(expectedSha256: String, actualSha256: String, delete: () -> Unit): HashVerdict {
        val verdict = verifyHash(expectedSha256, actualSha256)
        if (verdict == HashVerdict.MISMATCH) delete()
        return verdict
    }
}

enum class DeviceCpu { AARCH64, X86_64, OTHER }
enum class DeviceLibc { GNU, MUSL, UNKNOWN }

data class CraftAssetSelection(val asset: PinnedBinaryRelease?, val unavailableReason: String?)

object CraftReleaseRules {
    private const val ASSET = "craft-anything-0.7.0-linux-aarch64.tar.gz"

    fun selectAsset(cpu: DeviceCpu, libc: DeviceLibc): CraftAssetSelection {
        if (cpu != DeviceCpu.AARCH64) {
            return CraftAssetSelection(null, "Craft Anything has no release for this CPU.")
        }
        if (libc != DeviceLibc.GNU) {
            return CraftAssetSelection(
                null,
                "Craft Anything has no musl build; it is not available on Alpine Linux on this device.",
            )
        }
        return CraftAssetSelection(ReaPinned.craftAnything.copy(assetName = ASSET), null)
    }

    fun isSupported(cpu: DeviceCpu, libc: DeviceLibc): Boolean = selectAsset(cpu, libc).asset != null
}

enum class ReaMode { DIRECT, ON_DEMAND }

data class ReaFamilySelection(
    val families: Set<String> = emptySet(),
    val outputSchemaProfile: String = "off",
    val maxResponseBytes: Long = ReaPinned.REA_MIN_RESPONSE_BYTES,
)

object ReaFamilyRules {
    const val MAX_RESPONSE_BYTES_CAP = 512L * 1024L * 1024L

    fun validate(selection: ReaFamilySelection): List<String> {
        val errors = mutableListOf<String>()
        val unknown = selection.families - ReaPinned.reaToolFamilies.toSet()
        if (unknown.isNotEmpty()) errors += "Unknown REA tool families: ${unknown.sorted().joinToString(", ")}"
        if (selection.outputSchemaProfile !in ReaPinned.reaOutputSchemaProfiles) {
            errors += "Output schema profile must be off or compact."
        }
        if (selection.maxResponseBytes < ReaPinned.REA_MIN_RESPONSE_BYTES ||
            selection.maxResponseBytes > MAX_RESPONSE_BYTES_CAP
        ) {
            errors += "Response limit must be between 10 MiB and 512 MiB."
        }
        return errors
    }

    fun normalize(selection: ReaFamilySelection): ReaFamilySelection = selection.copy(
        families = ReaPinned.reaToolFamilies.filter { it in selection.families }.toSet(),
    )

    /** Environment for the REA MCP entry; empty families means "all families" (variable omitted). */
    fun buildEnvironment(selection: ReaFamilySelection): Map<String, String> {
        val normalized = normalize(selection)
        val env = linkedMapOf<String, String>()
        if (normalized.families.isNotEmpty()) {
            env["REA_MCP_TOOL_FAMILIES"] = normalized.families.joinToString(",")
        }
        env["REA_MCP_OUTPUT_SCHEMA_PROFILE"] = normalized.outputSchemaProfile
        if (normalized.maxResponseBytes != ReaPinned.REA_MIN_RESPONSE_BYTES) {
            env["REA_MCP_MAX_RESPONSE_BYTES"] = normalized.maxResponseBytes.toString()
        }
        return env
    }

    fun changingFamilies(selection: ReaFamilySelection): List<String> =
        ReaPinned.reaToolFamilies.filter { it in selection.families && it in ReaPinned.reaChangingFamilies }

    private val familyTokens = mapOf(
        "direct" to 900, "enhanced" to 1100, "native" to 1800, "artifact" to 1200,
        "managed" to 900, "firmware" to 700, "uefi" to 500, "android" to 1500,
        "pcap" to 500, "flutter" to 700, "frida" to 900, "apktool" to 700,
        "jeb" to 600, "adb" to 600, "browser" to 1100, "electron" to 900,
        "javascript-runtime" to 1200, "application" to 1200, "session" to 400,
    )

    /** Rough advertised-context cost. On demand exposes a small gateway instead of every tool. */
    fun estimateContextTokens(selection: ReaFamilySelection, mode: ReaMode): Int {
        val chosen = if (selection.families.isEmpty()) ReaPinned.reaToolFamilies else
            ReaPinned.reaToolFamilies.filter { it in selection.families }
        val base = if (mode == ReaMode.ON_DEMAND) 4 * 220 + 250 else 400
        val tools = if (mode == ReaMode.ON_DEMAND) 0 else chosen.sumOf { familyTokens[it] ?: 600 }
        val schemas = if (selection.outputSchemaProfile == "compact") 300 else 0
        return base + tools + schemas
    }
}

/** Atomic selection file: `key=value` lines; unknown keys survive updates. */
object ReaSelectionFile {
    private const val KEY_FAMILIES = "families"
    private const val KEY_PROFILE = "profile"
    private const val KEY_MAX = "maxResponseBytes"

    fun parse(text: String?): ReaFamilySelection {
        val map = text.orEmpty().lineSequence()
            .map { it.trim() }
            .filter { it.contains('=') }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
        val families = map["families"].orEmpty().split(',')
            .map { it.trim() }
            .filter { it in ReaPinned.reaToolFamilies }
            .toSet()
        val profile = map["profile"]?.takeIf { it in ReaPinned.reaOutputSchemaProfiles } ?: "off"
        val max = map["maxResponseBytes"]?.toLongOrNull()
            ?.takeIf { it >= ReaPinned.REA_MIN_RESPONSE_BYTES }
            ?: ReaPinned.REA_MIN_RESPONSE_BYTES
        return ReaFamilySelection(families, profile, max)
    }

    fun merge(existing: String?, selection: ReaFamilySelection): String {
        val normalized = ReaFamilyRules.normalize(selection)
        val kept = mutableListOf<String>()
        existing?.lineSequence()?.forEach { line ->
            val key = line.substringBefore('=', "").trim()
            if (key.isNotEmpty() && key != KEY_FAMILIES && key != KEY_PROFILE && key != KEY_MAX) {
                kept += line
            }
        }
        kept += "$KEY_FAMILIES=${normalized.families.joinToString(",")}"
        kept += "$KEY_PROFILE=${normalized.outputSchemaProfile}"
        kept += "$KEY_MAX=${normalized.maxResponseBytes}"
        return kept.joinToString("\n") + "\n"
    }
}

data class DoctorReport(val ok: Boolean, val missing: List<String>, val failed: Boolean)

object DoctorParser {
    private val okRegex = Regex("\"?ok\"?\\s*[:=]\\s*(true|false)", RegexOption.IGNORE_CASE)
    private val missingRegex = Regex("\"?missing\"?\\s*:\\s*\\[([^\\]]*)]", RegexOption.IGNORE_CASE)

    fun parseRea(json: String): DoctorReport {
        // rea 7.1.0 emits {"healthy":..,"environment_healthy":..,"checks":[{"name":..,"ok":..}],"providerInspections":[..]}.
        val healthy = Regex("\"healthy\"\\s*:\\s*(true|false)")
            .find(json)?.groupValues?.get(1)?.equals("true", ignoreCase = true) ?: false
        val legacyOk = okRegex.find(json)?.groupValues?.get(1)?.equals("true", ignoreCase = true) == true
        // Nested checks also contain "ok": true, so only fall back to the legacy key when the
        // real rea 7.1.0 "healthy" key is absent.
        val ok = if (json.contains("\"healthy\"")) healthy else legacyOk
        val checkRegex = Regex(
            "\\{[^{}]*\"name\"\\s*:\\s*\"([^\"]+)\"[^{}]*\"ok\"\\s*:\\s*false[^{}]*}",
            setOf(RegexOption.IGNORE_CASE),
        )
        val failing = checkRegex.findAll(json).map { it.groupValues[1] }.distinct().toList()
        val legacyMissing = missingRegex.find(json)?.groupValues?.get(1)
            ?.split(',')
            ?.map { it.trim().trim('"') }
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val missing = (failing + legacyMissing).distinct()
        return DoctorReport(ok = ok, missing = missing, failed = !ok && missing.isEmpty())
    }

    fun parseCraft(text: String): DoctorReport {
        val lower = text.lowercase()
        val missing = lower.lineSequence()
            .filter { it.contains("missing") || it.contains("not found") || it.contains("unavailable") }
            .map { it.trim().take(120) }
            .filter { it.isNotBlank() }
            .toList()
        val ok = (lower.contains("ok") || lower.contains("ready") || lower.contains("healthy")) &&
            missing.isEmpty() && !lower.contains("failed")
        val failed = lower.contains("failed") || lower.contains("error") && !ok
        return DoctorReport(ok = ok, missing = missing, failed = failed)
    }
}

data class SkillFile(val relativePath: String, val sizeBytes: Long, val sha256: String)

data class SkillPackage(
    val id: String,
    val sourceUrl: String,
    val commit: String,
    val files: List<SkillFile>,
    /** Folder inside the source repository that holds SKILL.md; empty for bundled skills. */
    val folder: String = "",
)

data class SkillValidation(val valid: Boolean, val errors: List<String>)

object SkillSafety {
    const val MAX_FILES = 32
    const val MAX_FILE_BYTES = 1024L * 1024L
    const val MAX_TOTAL_BYTES = 8L * 1024L * 1024L
    private val idRegex = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")
    private val commitRegex = Regex("^[a-f0-9]{40}$")

    fun validate(packageSpec: SkillPackage): SkillValidation {
        val errors = mutableListOf<String>()
        if (!idRegex.matches(packageSpec.id)) errors += "invalid skill id"
        if (packageSpec.sourceUrl.isBlank()) errors += "skill source is not recorded"
        if (!commitRegex.matches(packageSpec.commit)) errors += "skill commit must be a full SHA-1"
        if (packageSpec.files.isEmpty()) errors += "skill has no files"
        if (packageSpec.files.size > MAX_FILES) errors += "too many skill files"
        if (packageSpec.files.none { it.relativePath == "SKILL.md" }) errors += "SKILL.md is required"
        var total = 0L
        packageSpec.files.forEach { file ->
            if (!ReaFileSafety.isSafeRelativePath(file.relativePath)) {
                errors += "unsafe skill path: ${file.relativePath}"
            }
            if (file.sizeBytes <= 0L || file.sizeBytes > MAX_FILE_BYTES) errors += "bad skill file size: ${file.relativePath}"
            if (!ReaFileSafety.isSha256(file.sha256)) errors += "bad skill hash: ${file.relativePath}"
            total += file.sizeBytes
        }
        if (total > MAX_TOTAL_BYTES) errors += "skill package too large"
        return SkillValidation(errors.isEmpty(), errors)
    }

    /** Turns the pinned REA skill into a package specification for the installer. */
    fun pinnedReaSkill(): SkillPackage = SkillPackage(
        id = ReaPinned.reaSkill.id,
        sourceUrl = ReaPinned.reaSkill.sourceUrl,
        commit = ReaPinned.reaSkill.commit,
        files = ReaPinned.reaSkill.files.map { (path, hash) -> SkillFile(path, 1L, hash) },
        folder = ReaPinned.reaSkill.folder,
    )
}

/** Minimal wake-lock seam so the task runner can be tested without Android. */
interface ReaWakeLock {
    fun acquire()
    fun release()
}

object ReaTaskRunner {
    /** Runs [block] holding the lock; the lock is released on success, failure and cancellation. */
    fun <T> runWithWakeLock(lock: ReaWakeLock, block: () -> T): T {
        lock.acquire()
        return try {
            block()
        } finally {
            lock.release()
        }
    }
}