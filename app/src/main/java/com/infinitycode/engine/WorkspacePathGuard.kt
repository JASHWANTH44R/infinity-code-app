package com.infinitycode.engine

import android.os.StatFs
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

class WorkspaceEscapeException(message: String) : SecurityException(message)

class InsufficientStorageException(message: String) : IOException(message)

/**
 * Enforces strict confinement inside a single project workspace root shared by Chat, Editor,
 * Terminal, File Manager, and Git.
 *
 * Blocks:
 * - Relative traversal (`..`, nested `a/../../etc/passwd`)
 * - Absolute path escapes (`/etc/passwd`)
 * - Symlinks whose resolved canonical target escapes the workspace root
 * - Invalid/control-character filenames
 */
object WorkspacePathGuard {

    const val MIN_SAFETY_FREE_BYTES: Long = 10L * 1024L * 1024L // 10 MB safety floor

    fun normalizeRoot(workspaceRoot: File): File {
        if (!workspaceRoot.exists()) {
            workspaceRoot.mkdirs()
        }
        return workspaceRoot.canonicalFile
    }

    /**
     * Resolves [relativeOrChildPath] inside [workspaceRoot] and verifies that both the lexical
     * path and canonical resolved target stay strictly inside [workspaceRoot].
     */
    fun resolveInside(workspaceRoot: File, relativeOrChildPath: String): File {
        val canonicalRoot = normalizeRoot(workspaceRoot)
        val trimmed = relativeOrChildPath.trim()
        if (trimmed.contains('\u0000')) {
            throw WorkspaceEscapeException("Null byte in path is not allowed.")
        }
        val candidate = if (trimmed.isEmpty() || trimmed == ".") {
            canonicalRoot
        } else {
            val rawFile = File(trimmed)
            if (rawFile.isAbsolute) {
                rawFile
            } else {
                File(canonicalRoot, trimmed)
            }
        }
        return requireInside(canonicalRoot, candidate)
    }

    /**
     * Validates that [target] (and if it is a symlink, its resolved target) remains strictly
     * inside [workspaceRoot].
     */
    fun requireInside(workspaceRoot: File, target: File): File {
        val canonicalRoot = normalizeRoot(workspaceRoot)
        val canonicalTarget = try {
            target.canonicalFile
        } catch (t: Throwable) {
            throw WorkspaceEscapeException("Unable to resolve canonical path for ${target.name}: ${t.message}")
        }

        val rootPath = canonicalRoot.path
        val targetPath = canonicalTarget.path
        val isInside = targetPath == rootPath ||
            targetPath.startsWith(rootPath + File.separator)
        if (!isInside) {
            throw WorkspaceEscapeException(
                "Path traversal blocked: '${target.path}' resolves outside workspace root '$rootPath'."
            )
        }
        return canonicalTarget
    }

    /**
     * Validates a single file or directory name (no path separators, no `.` / `..`, no null bytes).
     */
    fun validateEntryName(name: String): String {
        val cleaned = name.trim()
        if (cleaned.isEmpty()) throw IllegalArgumentException("Name cannot be empty.")
        if (cleaned == "." || cleaned == "..") {
            throw WorkspaceEscapeException("Invalid entry name: '$cleaned'.")
        }
        if (cleaned.contains('/') || cleaned.contains('\\') || cleaned.contains('\u0000')) {
            throw WorkspaceEscapeException("Entry name cannot contain path separators: '$cleaned'.")
        }
        return cleaned
    }

    /**
     * Detects whether [file] is a symbolic link without following it.
     */
    fun isSymlink(file: File): Boolean {
        return try {
            Files.isSymbolicLink(file.toPath())
        } catch (_: Throwable) {
            try {
                val parentCanonical = file.parentFile?.canonicalFile ?: return false
                val fileWithCanonicalParent = File(parentCanonical, file.name)
                fileWithCanonicalParent.canonicalFile != fileWithCanonicalParent.absoluteFile
            } catch (_: Throwable) {
                false
            }
        }
    }

    /**
     * Returns symlink target string if [file] is a symlink, or null otherwise.
     */
    fun readSymlinkTarget(file: File): String? {
        if (!isSymlink(file)) return null
        return try {
            Files.readSymbolicLink(file.toPath()).toString()
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Returns true if [file] is a symlink whose target escapes [workspaceRoot] or does not exist.
     */
    fun isEscapingSymlink(workspaceRoot: File, file: File): Boolean {
        if (!isSymlink(file)) return false
        return try {
            requireInside(workspaceRoot, file)
            false
        } catch (_: WorkspaceEscapeException) {
            true
        }
    }

    /**
     * Checks whether [file] exists without following symlinks (detects dangling symlinks).
     */
    fun existsNoFollow(file: File): Boolean {
        return try {
            Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
        } catch (_: Throwable) {
            file.exists()
        }
    }

    /**
     * Verifies sufficient free storage exists on the filesystem containing [directory] before
     * copying, importing, or writing [requiredBytes].
     */
    fun ensureFreeSpace(
        directory: File,
        requiredBytes: Long,
        safetyMarginBytes: Long = MIN_SAFETY_FREE_BYTES,
    ) {
        val target = if (directory.exists()) directory else (directory.parentFile ?: directory)
        val available = availableBytes(target)
        if (available != null && available < requiredBytes + safetyMarginBytes) {
            val availMb = available / (1024 * 1024)
            val needMb = (requiredBytes + safetyMarginBytes) / (1024 * 1024)
            throw InsufficientStorageException(
                "Low storage: ${availMb} MB available, need at least ${needMb} MB."
            )
        }
    }

    fun availableBytes(directory: File): Long? {
        val statFsBytes = runCatching { StatFs(directory.absolutePath).availableBytes }.getOrNull()
        if (statFsBytes != null && statFsBytes > 0L) return statFsBytes
        return runCatching { directory.usableSpace }.getOrNull()?.takeIf { it > 0L } ?: statFsBytes
    }

    fun relativePathFromRoot(workspaceRoot: File, target: File): String {
        val rootPath = normalizeRoot(workspaceRoot).path
        val targetPath = requireInside(workspaceRoot, target).path
        return if (targetPath == rootPath) "" else targetPath.removePrefix(rootPath + File.separator)
    }

    fun toGuestLinuxPath(rootfsDir: File, hostTarget: File): String {
        val rootfsPath = rootfsDir.canonicalPath
        val targetPath = hostTarget.canonicalPath
        return if (targetPath.startsWith(rootfsPath + File.separator)) {
            targetPath.removePrefix(rootfsPath)
        } else {
            "/root/workspace"
        }
    }
}
