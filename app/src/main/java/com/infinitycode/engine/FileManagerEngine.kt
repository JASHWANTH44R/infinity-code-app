package com.infinitycode.engine

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class FileManagerTab(val label: String) {
    LINUX_PROJECT("Linux Project"),
    ANDROID_SAF("Android Folders"),
}

data class LinuxFileItem(
    val name: String,
    val absolutePath: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isHidden: Boolean,
    val isSymlink: Boolean,
    val symlinkTarget: String?,
    val isEscapingSymlink: Boolean,
    val isReadable: Boolean,
    val isLargeFile: Boolean,
    val matchedContentLine: String? = null,
)

data class AndroidDocItem(
    val name: String,
    val uriString: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
    val canRead: Boolean,
    val canWrite: Boolean,
    val isLargeFile: Boolean,
    val matchedContentLine: String? = null,
)

data class FilePreviewResult(
    val name: String,
    val totalSizeBytes: Long,
    val isBinary: Boolean,
    val isTruncated: Boolean,
    val previewText: String,
    val warning: String? = null,
)

/**
 * Dual-filesystem engine for the File Manager with:
 * - Strictly confined Linux Project filesystem operations ([WorkspacePathGuard])
 * - User-approved Android SAF [DocumentFile] browsing & operations
 * - Explicit streaming bridge between Android SAF storage and Linux workspace (never assumes
 *   Android paths map to Linux paths)
 * - Symlink, hidden file, huge-file, low-storage, and permission-denied safeguards
 */
class FileManagerEngine {

    companion object {
        const val LARGE_FILE_THRESHOLD_BYTES: Long = 2L * 1024L * 1024L // 2 MB
        const val MAX_PREVIEW_BYTES: Int = 128 * 1024 // 128 KB bounded preview
        const val MAX_CONTENT_SEARCH_FILE_BYTES: Long = 1024L * 1024L // 1 MB per file for text search
        private const val COPY_BUFFER_SIZE = 32 * 1024
    }

    // -------------------------------------------------------------------------
    // Tab 1: Confined Linux Project Filesystem
    // -------------------------------------------------------------------------

    suspend fun listLinuxDirectory(
        workspaceRoot: File,
        relativeDir: String,
        showHidden: Boolean,
    ): List<LinuxFileItem> = withContext(Dispatchers.IO) {
        val dir = WorkspacePathGuard.resolveInside(workspaceRoot, relativeDir)
        if (!dir.exists()) throw IOException("Directory does not exist: $relativeDir")
        if (!dir.isDirectory) throw IOException("Not a directory: ${dir.name}")
        if (!dir.canRead()) throw SecurityException("Permission denied reading directory '${dir.name}'.")

        val raw = dir.listFiles()
            ?: throw SecurityException("Permission denied listing '${dir.name}'.")

        raw.mapNotNull { file ->
            val hidden = file.name.startsWith(".")
            if (!showHidden && hidden) return@mapNotNull null
            toLinuxFileItem(workspaceRoot, file)
        }.sortedWith(compareByDescending<LinuxFileItem> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    suspend fun searchLinuxFiles(
        workspaceRoot: File,
        query: String,
        searchContents: Boolean,
        showHidden: Boolean,
        maxResults: Int = 150,
    ): List<LinuxFileItem> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val root = WorkspacePathGuard.normalizeRoot(workspaceRoot)
        val results = mutableListOf<LinuxFileItem>()
        val queue = ArrayDeque<File>()
        queue.add(root)

        while (queue.isNotEmpty() && results.size < maxResults) {
            val dir = queue.removeFirst()
            if (!dir.canRead()) continue
            val children = dir.listFiles() ?: continue
            for (child in children) {
                if (results.size >= maxResults) break
                val hidden = child.name.startsWith(".")
                if (!showHidden && hidden) continue
                val isSym = WorkspacePathGuard.isSymlink(child)
                if (isSym && WorkspacePathGuard.isEscapingSymlink(root, child)) continue

                val nameMatch = child.name.contains(q, ignoreCase = true)
                var contentMatch: String? = null
                if (!nameMatch && searchContents && !child.isDirectory && !isSym &&
                    child.canRead() && child.length() <= MAX_CONTENT_SEARCH_FILE_BYTES
                ) {
                    contentMatch = findMatchingLineInStream(child.inputStream(), q)
                }

                if (nameMatch || contentMatch != null) {
                    results.add(toLinuxFileItem(root, child, matchedContentLine = contentMatch))
                }
                if (child.isDirectory && !isSym && child.name !in setOf(".git", "node_modules")) {
                    queue.add(child)
                }
            }
        }
        results.sortedWith(compareByDescending<LinuxFileItem> { it.isDirectory }.thenBy { it.relativePath.lowercase() })
    }

    suspend fun createLinuxEntry(
        workspaceRoot: File,
        parentRelativeDir: String,
        name: String,
        isDirectory: Boolean,
    ): File = withContext(Dispatchers.IO) {
        val safeName = WorkspacePathGuard.validateEntryName(name)
        val parent = WorkspacePathGuard.resolveInside(workspaceRoot, parentRelativeDir)
        if (!parent.canWrite()) throw SecurityException("Permission denied creating in '${parent.name}'.")
        WorkspacePathGuard.ensureFreeSpace(parent, 4096L)

        val target = WorkspacePathGuard.resolveInside(workspaceRoot, File(parent, safeName).path)
        if (WorkspacePathGuard.existsNoFollow(target)) {
            throw IOException("An entry named '$safeName' already exists.")
        }
        if (isDirectory) {
            if (!target.mkdirs()) throw IOException("Failed to create folder '$safeName'.")
        } else {
            if (!target.createNewFile()) throw IOException("Failed to create file '$safeName'.")
        }
        target
    }

    suspend fun renameLinuxEntry(
        workspaceRoot: File,
        relativePath: String,
        newName: String,
    ): File = withContext(Dispatchers.IO) {
        val safeName = WorkspacePathGuard.validateEntryName(newName)
        val source = WorkspacePathGuard.resolveInside(workspaceRoot, relativePath)
        val parent = source.parentFile ?: throw IOException("Cannot rename workspace root.")
        val target = WorkspacePathGuard.resolveInside(workspaceRoot, File(parent, safeName).path)
        if (WorkspacePathGuard.existsNoFollow(target)) {
            throw IOException("Target '$safeName' already exists.")
        }
        if (!source.renameTo(target)) {
            throw IOException("Permission denied or unable to rename '${source.name}'.")
        }
        target
    }

    suspend fun copyOrMoveLinuxEntry(
        workspaceRoot: File,
        sourceRelativePath: String,
        destRelativeDir: String,
        move: Boolean,
    ): File = withContext(Dispatchers.IO) {
        val source = WorkspacePathGuard.resolveInside(workspaceRoot, sourceRelativePath)
        val destDir = WorkspacePathGuard.resolveInside(workspaceRoot, destRelativeDir)
        if (!destDir.isDirectory) throw IOException("Destination is not a directory.")
        if (!source.canRead()) throw SecurityException("Permission denied reading '${source.name}'.")
        if (!destDir.canWrite()) throw SecurityException("Permission denied writing to '${destDir.name}'.")

        val dest = WorkspacePathGuard.resolveInside(workspaceRoot, File(destDir, source.name).path)
        if (dest.canonicalPath == source.canonicalPath) {
            throw IOException("Source and destination are the same.")
        }
        if (source.isDirectory && dest.canonicalPath.startsWith(source.canonicalPath + File.separator)) {
            throw IOException("Cannot copy or move a folder into itself.")
        }

        if (move) {
            if (source.renameTo(dest)) return@withContext dest
        }

        val requiredBytes = calculateSizeSafely(workspaceRoot, source)
        WorkspacePathGuard.ensureFreeSpace(destDir, requiredBytes)
        copyFileOrTreeSafely(workspaceRoot, source, dest)
        if (move) {
            source.deleteRecursively()
        }
        dest
    }

    suspend fun deleteLinuxEntry(
        workspaceRoot: File,
        relativePath: String,
    ) = withContext(Dispatchers.IO) {
        val root = WorkspacePathGuard.normalizeRoot(workspaceRoot)
        val candidate = File(root, relativePath)
        // Allow deleting dangling/escaping symlinks safely without following them.
        if (WorkspacePathGuard.isSymlink(candidate)) {
            val parentCanonical = candidate.parentFile?.canonicalFile
                ?: throw WorkspaceEscapeException("Invalid symlink parent.")
            WorkspacePathGuard.requireInside(root, parentCanonical)
            if (!candidate.delete()) throw IOException("Failed to remove symlink '${candidate.name}'.")
            return@withContext
        }
        val target = WorkspacePathGuard.requireInside(root, candidate)
        if (target.canonicalPath == root.canonicalPath) {
            throw WorkspaceEscapeException("Cannot delete workspace root from File Manager.")
        }
        if (!target.deleteRecursively()) {
            throw IOException("Permission denied deleting '${target.name}'.")
        }
    }

    suspend fun previewLinuxFile(
        workspaceRoot: File,
        relativePath: String,
    ): FilePreviewResult = withContext(Dispatchers.IO) {
        val target = WorkspacePathGuard.resolveInside(workspaceRoot, relativePath)
        if (!target.exists() || target.isDirectory) {
            throw IOException("Cannot preview directory or missing file.")
        }
        if (!target.canRead()) {
            throw SecurityException("Permission denied reading '${target.name}'.")
        }
        val totalBytes = target.length()
        target.inputStream().use { input ->
            readBoundedPreview(target.name, totalBytes, input)
        }
    }

    // -------------------------------------------------------------------------
    // Tab 2: User-Approved Android SAF Folders
    // -------------------------------------------------------------------------

    suspend fun listAndroidDirectory(
        context: Context,
        treeOrDirUri: Uri,
        showHidden: Boolean,
    ): List<AndroidDocItem> = withContext(Dispatchers.IO) {
        val doc = resolveDocumentDir(context, treeOrDirUri)
        if (!doc.canRead()) {
            throw SecurityException("Permission denied reading Android folder. Re-approve folder access.")
        }
        doc.listFiles().mapNotNull { child ->
            val name = child.name ?: return@mapNotNull null
            if (!showHidden && name.startsWith(".")) return@mapNotNull null
            val size = child.length().coerceAtLeast(0L)
            AndroidDocItem(
                name = name,
                uriString = child.uri.toString(),
                isDirectory = child.isDirectory,
                sizeBytes = size,
                lastModifiedMs = child.lastModified(),
                mimeType = child.type ?: if (child.isDirectory) "vnd.android.document/directory" else "application/octet-stream",
                canRead = child.canRead(),
                canWrite = child.canWrite(),
                isLargeFile = !child.isDirectory && size >= LARGE_FILE_THRESHOLD_BYTES,
            )
        }.sortedWith(compareByDescending<AndroidDocItem> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    suspend fun searchAndroidDirectory(
        context: Context,
        rootUri: Uri,
        query: String,
        searchContents: Boolean,
        showHidden: Boolean,
        maxResults: Int = 100,
    ): List<AndroidDocItem> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val root = resolveDocumentDir(context, rootUri)
        if (!root.canRead()) throw SecurityException("Permission denied searching Android folder.")

        val results = mutableListOf<AndroidDocItem>()
        val queue = ArrayDeque<DocumentFile>()
        queue.add(root)

        while (queue.isNotEmpty() && results.size < maxResults) {
            val dir = queue.removeFirst()
            for (child in dir.listFiles()) {
                if (results.size >= maxResults) break
                val name = child.name ?: continue
                if (!showHidden && name.startsWith(".")) continue
                val size = child.length().coerceAtLeast(0L)

                val nameMatch = name.contains(q, ignoreCase = true)
                var contentMatch: String? = null
                if (!nameMatch && searchContents && child.isFile && child.canRead() && size <= MAX_CONTENT_SEARCH_FILE_BYTES) {
                    contentMatch = runCatching {
                        context.contentResolver.openInputStream(child.uri)?.use { stream ->
                            findMatchingLineInStream(stream, q)
                        }
                    }.getOrNull()
                }
                if (nameMatch || contentMatch != null) {
                    results.add(
                        AndroidDocItem(
                            name = name,
                            uriString = child.uri.toString(),
                            isDirectory = child.isDirectory,
                            sizeBytes = size,
                            lastModifiedMs = child.lastModified(),
                            mimeType = child.type.orEmpty(),
                            canRead = child.canRead(),
                            canWrite = child.canWrite(),
                            isLargeFile = !child.isDirectory && size >= LARGE_FILE_THRESHOLD_BYTES,
                            matchedContentLine = contentMatch,
                        )
                    )
                }
                if (child.isDirectory) queue.add(child)
            }
        }
        results
    }

    suspend fun createAndroidEntry(
        context: Context,
        parentUri: Uri,
        name: String,
        isDirectory: Boolean,
    ): DocumentFile = withContext(Dispatchers.IO) {
        val safeName = WorkspacePathGuard.validateEntryName(name)
        val parent = resolveDocumentDir(context, parentUri)
        if (!parent.canWrite()) throw SecurityException("Permission denied creating in Android folder.")
        val created = if (isDirectory) {
            parent.createDirectory(safeName)
        } else {
            parent.createFile("text/plain", safeName)
        }
        created ?: throw IOException("Android storage provider refused to create '$safeName'.")
    }

    suspend fun renameAndroidEntry(
        context: Context,
        docUri: Uri,
        newName: String,
    ) = withContext(Dispatchers.IO) {
        val safeName = WorkspacePathGuard.validateEntryName(newName)
        val doc = DocumentFile.fromSingleUri(context, docUri)
            ?: DocumentFile.fromTreeUri(context, docUri)
            ?: throw IOException("Document not found.")
        if (!doc.canWrite()) throw SecurityException("Permission denied renaming document.")
        if (!doc.renameTo(safeName)) throw IOException("Could not rename document to '$safeName'.")
    }

    suspend fun deleteAndroidEntry(
        context: Context,
        docUri: Uri,
    ) = withContext(Dispatchers.IO) {
        val doc = DocumentFile.fromSingleUri(context, docUri)
            ?: DocumentFile.fromTreeUri(context, docUri)
            ?: throw IOException("Document not found.")
        if (!doc.canWrite()) throw SecurityException("Permission denied deleting document.")
        if (!doc.delete()) throw IOException("Failed to delete Android document.")
    }

    suspend fun previewAndroidDocument(
        context: Context,
        docUri: Uri,
        name: String,
        sizeBytes: Long,
    ): FilePreviewResult = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(docUri)?.use { input ->
            readBoundedPreview(name, sizeBytes, input)
        } ?: throw SecurityException("Permission denied opening '$name'.")
    }

    // -------------------------------------------------------------------------
    // Explicit Bridge: Android SAF <-> Linux Project Filesystem
    // -------------------------------------------------------------------------

    /**
     * Explicitly copies an Android SAF document/folder into a confined Linux project directory.
     */
    suspend fun copyAndroidToLinux(
        context: Context,
        sourceDocUri: Uri,
        sourceName: String,
        isDirectory: Boolean,
        workspaceRoot: File,
        destRelativeDir: String,
    ): Long = withContext(Dispatchers.IO) {
        val destDir = WorkspacePathGuard.resolveInside(workspaceRoot, destRelativeDir)
        if (!destDir.canWrite()) throw SecurityException("Permission denied writing to '${destDir.name}'.")
        val safeName = WorkspacePathGuard.validateEntryName(sourceName)
        val destTarget = WorkspacePathGuard.resolveInside(workspaceRoot, File(destDir, safeName).path)

        if (isDirectory) {
            val srcTree = resolveDocumentDir(context, sourceDocUri)
            destTarget.mkdirs()
            copyDocTreeToLinux(context, srcTree, destTarget, workspaceRoot)
        } else {
            val doc = DocumentFile.fromSingleUri(context, sourceDocUri)
            val expectedBytes = doc?.length()?.coerceAtLeast(0L) ?: 0L
            WorkspacePathGuard.ensureFreeSpace(workspaceRoot, expectedBytes)
            context.contentResolver.openInputStream(sourceDocUri)?.use { input ->
                destTarget.outputStream().use { output ->
                    streamCopyChecked(input, output)
                }
            } ?: throw SecurityException("Permission denied reading Android file '$safeName'.")
        }
    }

    /**
     * Explicitly copies a confined Linux project file/folder out to a user-approved Android SAF folder.
     */
    suspend fun copyLinuxToAndroid(
        context: Context,
        workspaceRoot: File,
        sourceRelativePath: String,
        destAndroidFolderUri: Uri,
    ): Long = withContext(Dispatchers.IO) {
        val source = WorkspacePathGuard.resolveInside(workspaceRoot, sourceRelativePath)
        if (!source.canRead()) throw SecurityException("Permission denied reading '${source.name}'.")
        val destFolder = resolveDocumentDir(context, destAndroidFolderUri)
        if (!destFolder.canWrite()) throw SecurityException("Permission denied writing to destination Android folder.")

        if (source.isDirectory) {
            val sub = destFolder.findFile(source.name)?.takeIf { it.isDirectory }
                ?: destFolder.createDirectory(source.name)
                ?: throw IOException("Could not create folder '${source.name}' in Android storage.")
            copyLinuxTreeToDoc(context, workspaceRoot, source, sub)
        } else {
            destFolder.findFile(source.name)?.delete()
            val outDoc = destFolder.createFile("application/octet-stream", source.name)
                ?: throw IOException("Could not create file '${source.name}' in Android storage.")
            source.inputStream().use { input ->
                context.contentResolver.openOutputStream(outDoc.uri, "wt")?.use { output ->
                    streamCopyChecked(input, output)
                } ?: throw SecurityException("Permission denied opening output stream for '${source.name}'.")
            }
        }
    }

    /**
     * Direct stream bridge helper (used by both SAF bridge and unit tests simulating cross-tab copy).
     */
    fun streamCopyBetweenFiles(
        source: File,
        destWorkspaceRoot: File,
        destRelativePath: String,
    ): Long {
        if (!source.exists()) throw IOException("Source does not exist: ${source.path}")
        if (!source.canRead()) throw SecurityException("Permission denied reading '${source.name}'.")
        val target = WorkspacePathGuard.resolveInside(destWorkspaceRoot, destRelativePath)
        WorkspacePathGuard.ensureFreeSpace(destWorkspaceRoot, source.length())
        target.parentFile?.mkdirs()
        return source.inputStream().use { input ->
            target.outputStream().use { output ->
                streamCopyChecked(input, output)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private fun toLinuxFileItem(
        workspaceRoot: File,
        file: File,
        matchedContentLine: String? = null,
    ): LinuxFileItem {
        val isSym = WorkspacePathGuard.isSymlink(file)
        val symTarget = if (isSym) WorkspacePathGuard.readSymlinkTarget(file) else null
        val escaping = if (isSym) WorkspacePathGuard.isEscapingSymlink(workspaceRoot, file) else false
        val rel = if (escaping) {
            file.absolutePath.removePrefix(workspaceRoot.canonicalPath + File.separator)
        } else {
            runCatching { WorkspacePathGuard.relativePathFromRoot(workspaceRoot, file) }
                .getOrElse { file.name }
        }
        val size = if (!file.isDirectory && !escaping) file.length() else 0L
        return LinuxFileItem(
            name = file.name,
            absolutePath = file.absolutePath,
            relativePath = rel,
            isDirectory = !escaping && file.isDirectory,
            sizeBytes = size,
            lastModifiedMs = file.lastModified(),
            isHidden = file.name.startsWith("."),
            isSymlink = isSym,
            symlinkTarget = symTarget,
            isEscapingSymlink = escaping,
            isReadable = !escaping && file.canRead(),
            isLargeFile = !file.isDirectory && size >= LARGE_FILE_THRESHOLD_BYTES,
            matchedContentLine = matchedContentLine,
        )
    }

    private fun resolveDocumentDir(context: Context, uri: Uri): DocumentFile {
        return DocumentFile.fromTreeUri(context, uri)
            ?: DocumentFile.fromSingleUri(context, uri)
            ?: throw IOException("Cannot open Android folder URI.")
    }

    private fun copyDocTreeToLinux(
        context: Context,
        srcDoc: DocumentFile,
        destDir: File,
        workspaceRoot: File,
    ): Long {
        var total = 0L
        for (child in srcDoc.listFiles()) {
            val safeName = WorkspacePathGuard.validateEntryName(child.name ?: continue)
            val destChild = WorkspacePathGuard.resolveInside(workspaceRoot, File(destDir, safeName).path)
            if (child.isDirectory) {
                destChild.mkdirs()
                total += copyDocTreeToLinux(context, child, destChild, workspaceRoot)
            } else {
                WorkspacePathGuard.ensureFreeSpace(workspaceRoot, child.length().coerceAtLeast(0L))
                context.contentResolver.openInputStream(child.uri)?.use { input ->
                    destChild.outputStream().use { output ->
                        total += streamCopyChecked(input, output)
                    }
                } ?: throw SecurityException("Permission denied reading '$safeName'.")
            }
        }
        return total
    }

    private fun copyLinuxTreeToDoc(
        context: Context,
        workspaceRoot: File,
        srcDir: File,
        destFolder: DocumentFile,
    ): Long {
        var total = 0L
        val children = srcDir.listFiles() ?: return 0L
        for (child in children) {
            if (WorkspacePathGuard.isSymlink(child)) continue
            val confined = WorkspacePathGuard.requireInside(workspaceRoot, child)
            if (confined.isDirectory) {
                val sub = destFolder.findFile(confined.name)?.takeIf { it.isDirectory }
                    ?: destFolder.createDirectory(confined.name)
                    ?: throw IOException("Could not create folder '${confined.name}'.")
                total += copyLinuxTreeToDoc(context, workspaceRoot, confined, sub)
            } else {
                destFolder.findFile(confined.name)?.delete()
                val outDoc = destFolder.createFile("application/octet-stream", confined.name)
                    ?: throw IOException("Could not create file '${confined.name}'.")
                confined.inputStream().use { input ->
                    context.contentResolver.openOutputStream(outDoc.uri, "wt")?.use { output ->
                        total += streamCopyChecked(input, output)
                    } ?: throw SecurityException("Permission denied writing '${confined.name}'.")
                }
            }
        }
        return total
    }

    private fun calculateSizeSafely(workspaceRoot: File, file: File): Long {
        if (WorkspacePathGuard.isSymlink(file)) return 0L
        val confined = WorkspacePathGuard.requireInside(workspaceRoot, file)
        if (!confined.isDirectory) return confined.length()
        return confined.listFiles()?.sumOf { calculateSizeSafely(workspaceRoot, it) } ?: 0L
    }

    private fun copyFileOrTreeSafely(workspaceRoot: File, src: File, dst: File) {
        if (WorkspacePathGuard.isSymlink(src)) return
        val confinedSrc = WorkspacePathGuard.requireInside(workspaceRoot, src)
        val confinedDst = WorkspacePathGuard.resolveInside(workspaceRoot, dst.path)
        if (confinedSrc.isDirectory) {
            confinedDst.mkdirs()
            confinedSrc.listFiles()?.forEach { child ->
                copyFileOrTreeSafely(workspaceRoot, child, File(confinedDst, child.name))
            }
        } else {
            confinedSrc.inputStream().use { input ->
                confinedDst.outputStream().use { output ->
                    streamCopyChecked(input, output)
                }
            }
        }
    }

    private fun streamCopyChecked(input: InputStream, output: OutputStream): Long {
        val buf = ByteArray(COPY_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            output.write(buf, 0, read)
            total += read
        }
        output.flush()
        return total
    }

    internal fun readBoundedPreview(
        name: String,
        totalSizeBytes: Long,
        input: InputStream,
    ): FilePreviewResult {
        val buffer = ByteArray(MAX_PREVIEW_BYTES + 1)
        var filled = 0
        while (filled < buffer.size) {
            val n = input.read(buffer, filled, buffer.size - filled)
            if (n <= 0) break
            filled += n
        }
        val truncated = filled > MAX_PREVIEW_BYTES || totalSizeBytes > MAX_PREVIEW_BYTES
        val sliceLen = minOf(filled, MAX_PREVIEW_BYTES)

        // Detect binary content by checking for NUL bytes in first 8 KB.
        val probeLen = minOf(sliceLen, 8192)
        var nulCount = 0
        for (i in 0 until probeLen) {
            if (buffer[i].toInt() == 0) nulCount++
        }
        val isBinary = nulCount > 0
        if (isBinary) {
            return FilePreviewResult(
                name = name,
                totalSizeBytes = totalSizeBytes,
                isBinary = true,
                isTruncated = truncated,
                previewText = "",
                warning = "Binary file (${formatSize(totalSizeBytes)}). Text preview is disabled.",
            )
        }

        val text = String(buffer, 0, sliceLen, Charsets.UTF_8)
        val warning = if (truncated) {
            "Large file (${formatSize(totalSizeBytes)}): showing first ${MAX_PREVIEW_BYTES / 1024} KB only."
        } else {
            null
        }
        return FilePreviewResult(
            name = name,
            totalSizeBytes = totalSizeBytes,
            isBinary = false,
            isTruncated = truncated,
            previewText = text,
            warning = warning,
        )
    }

    private fun findMatchingLineInStream(input: InputStream, query: String): String? {
        return runCatching {
            input.bufferedReader(Charsets.UTF_8).use { reader ->
                var lineNum = 0
                while (lineNum < 4_000) {
                    val line = reader.readLine() ?: break
                    lineNum++
                    if (line.indexOf('\u0000') >= 0) return@use null // Binary file
                    if (line.contains(query, ignoreCase = true)) {
                        return@use "L$lineNum: ${line.trim().take(100)}"
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
