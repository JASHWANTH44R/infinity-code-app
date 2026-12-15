package com.infinitycode.editor

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.infinitycode.engine.FileManagerEngine
import com.infinitycode.engine.LinuxFileItem
import com.infinitycode.engine.WorkspacePathGuard
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class EditorFileKind {
    TEXT,
    IMAGE,
    BINARY,
}

data class FuzzyFileMatch(
    val relativePath: String,
    val name: String,
    val score: Int,
)

/**
 * Workspace-confined file explorer engine shared by [com.infinitycode.viewmodel.EditorViewModel]
 * and [com.infinitycode.ui.screens.EditorExplorerDrawerSheet].
 *
 * Every filesystem operation delegates through [WorkspacePathGuard] and [FileManagerEngine]
 * so symlinks escaping the project root can never be followed and Android SAF imports always
 * stream explicitly into the Linux workspace.
 */
class EditorExplorerEngine(
    private val fileManagerEngine: FileManagerEngine = FileManagerEngine(),
) {

    suspend fun listFolderChildren(
        workspaceRoot: File,
        relativeDir: String,
        showHidden: Boolean = true,
    ): List<LinuxFileItem> = fileManagerEngine.listLinuxDirectory(
        workspaceRoot = workspaceRoot,
        relativeDir = relativeDir,
        showHidden = showHidden,
    )

    suspend fun searchProjectFilesFuzzy(
        workspaceRoot: File,
        query: String,
        includeIgnored: Boolean = false,
        maxResults: Int = 60,
    ): List<FuzzyFileMatch> = withContext(Dispatchers.IO) {
        val needle = query.trim()
        if (needle.isEmpty()) return@withContext emptyList()
        val root = WorkspacePathGuard.normalizeRoot(workspaceRoot)
        if (!root.exists() || !root.isDirectory || !root.canRead()) {
            return@withContext emptyList()
        }

        val matches = ArrayList<FuzzyFileMatch>()
        val queue = ArrayDeque<File>()
        queue.add(root)
        var visitedFiles = 0
        val maxScannedEntries = 20_000

        while (queue.isNotEmpty() && visitedFiles < maxScannedEntries) {
            val dir = queue.removeFirst()
            if (!dir.canRead()) continue
            val children = dir.listFiles() ?: continue
            for (child in children) {
                visitedFiles++
                val isSym = WorkspacePathGuard.isSymlink(child)
                if (isSym && WorkspacePathGuard.isEscapingSymlink(root, child)) continue

                if (child.isDirectory) {
                    if (!includeIgnored && child.name in DEFAULT_IGNORED_DIRS) continue
                    if (!isSym) queue.add(child)
                } else {
                    val rel = runCatching {
                        WorkspacePathGuard.relativePathFromRoot(root, child)
                    }.getOrNull() ?: continue
                    val score = fuzzyScore(needle, child.name, rel)
                    if (score > 0) {
                        matches.add(
                            FuzzyFileMatch(
                                relativePath = rel,
                                name = child.name,
                                score = score,
                            )
                        )
                    }
                }
            }
        }

        matches.sortedWith(
            compareByDescending<FuzzyFileMatch> { it.score }
                .thenBy { it.name.length }
                .thenBy { it.relativePath.lowercase() }
        ).take(maxResults)
    }

    suspend fun createFileWithOptionalTemplate(
        workspaceRoot: File,
        parentRelativeDir: String,
        name: String,
        useTemplate: Boolean,
    ): File = withContext(Dispatchers.IO) {
        val created = fileManagerEngine.createLinuxEntry(
            workspaceRoot = workspaceRoot,
            parentRelativeDir = parentRelativeDir,
            name = name,
            isDirectory = false,
        )
        if (useTemplate) {
            val template = templateForFilename(created.name)
            if (template.isNotEmpty()) {
                val bytes = template.toByteArray(Charsets.UTF_8)
                WorkspacePathGuard.ensureFreeSpace(created.parentFile ?: workspaceRoot, bytes.size.toLong())
                created.writeBytes(bytes)
            }
        }
        created
    }

    suspend fun createFolder(
        workspaceRoot: File,
        parentRelativeDir: String,
        name: String,
    ): File = fileManagerEngine.createLinuxEntry(
        workspaceRoot = workspaceRoot,
        parentRelativeDir = parentRelativeDir,
        name = name,
        isDirectory = true,
    )

    suspend fun renameEntry(
        workspaceRoot: File,
        relativePath: String,
        newName: String,
    ): File = fileManagerEngine.renameLinuxEntry(
        workspaceRoot = workspaceRoot,
        relativePath = relativePath,
        newName = newName,
    )

    suspend fun duplicateEntry(
        workspaceRoot: File,
        relativePath: String,
    ): File = withContext(Dispatchers.IO) {
        val source = WorkspacePathGuard.resolveInside(workspaceRoot, relativePath)
        val parent = source.parentFile ?: throw IOException("Cannot duplicate project root.")
        if (!parent.canWrite()) throw SecurityException("Permission denied creating copy in '${parent.name}'.")

        val base = source.nameWithoutExtension
        val ext = source.extension
        var counter = 1
        var target: File
        while (true) {
            val suffix = if (counter == 1) "_copy" else "_copy_$counter"
            val candidateName = if (!source.isDirectory && ext.isNotEmpty()) {
                "$base$suffix.$ext"
            } else {
                "${source.name}$suffix"
            }
            target = WorkspacePathGuard.resolveInside(workspaceRoot, File(parent, candidateName).path)
            if (!WorkspacePathGuard.existsNoFollow(target)) break
            counter++
        }

        if (source.isDirectory) {
            target.mkdirs()
            copyDirectoryConfined(workspaceRoot, source, target)
        } else {
            WorkspacePathGuard.ensureFreeSpace(parent, source.length())
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
        target
    }

    suspend fun deleteEntry(
        workspaceRoot: File,
        relativePath: String,
    ) {
        fileManagerEngine.deleteLinuxEntry(workspaceRoot, relativePath)
    }

    suspend fun importFromAndroidSaf(
        context: Context,
        uri: Uri,
        isDirectory: Boolean,
        workspaceRoot: File,
        destRelativeDir: String,
    ): Pair<String, Long> = withContext(Dispatchers.IO) {
        val resolvedName = resolveAndroidDisplayName(context, uri, isDirectory)
        val safeName = WorkspacePathGuard.validateEntryName(resolvedName)
        val bytes = fileManagerEngine.copyAndroidToLinux(
            context = context,
            sourceDocUri = uri,
            sourceName = safeName,
            isDirectory = isDirectory,
            workspaceRoot = workspaceRoot,
            destRelativeDir = destRelativeDir,
        )
        val normalizedParent = destRelativeDir.trim().trim('/')
        val destRel = if (normalizedParent.isEmpty()) safeName else "$normalizedParent/$safeName"
        destRel to bytes
    }

    private fun resolveAndroidDisplayName(
        context: Context,
        uri: Uri,
        isDirectory: Boolean,
    ): String {
        val doc = if (isDirectory) {
            DocumentFile.fromTreeUri(context, uri)
        } else {
            DocumentFile.fromSingleUri(context, uri)
        }
        doc?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }

        if (!isDirectory) {
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val name = cursor.getString(idx)?.trim()
                            if (!name.isNullOrEmpty()) return name
                        }
                    }
                }
            }
        }

        val lastSeg = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')?.trim()
        return lastSeg?.takeIf { it.isNotEmpty() } ?: if (isDirectory) "imported_folder" else "imported_file"
    }

    private fun copyDirectoryConfined(workspaceRoot: File, srcDir: File, dstDir: File) {
        val children = srcDir.listFiles() ?: return
        for (child in children) {
            if (WorkspacePathGuard.isSymlink(child)) continue
            val confinedSrc = WorkspacePathGuard.requireInside(workspaceRoot, child)
            val confinedDst = WorkspacePathGuard.resolveInside(workspaceRoot, File(dstDir, child.name).path)
            if (confinedSrc.isDirectory) {
                confinedDst.mkdirs()
                copyDirectoryConfined(workspaceRoot, confinedSrc, confinedDst)
            } else {
                WorkspacePathGuard.ensureFreeSpace(dstDir, confinedSrc.length())
                confinedSrc.inputStream().use { input ->
                    confinedDst.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            }
        }
    }

    companion object {
        private val DEFAULT_IGNORED_DIRS = setOf(
            ".git",
            "node_modules",
            "build",
            "dist",
            ".gradle",
            "__pycache__",
            ".next",
            "target",
        )

        private val IMAGE_EXTENSIONS = setOf(
            "png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "ico",
        )

        private val KNOWN_BINARY_EXTENSIONS = setOf(
            "so", "apk", "aab", "jar", "aar", "dex", "class", "o", "a",
            "zip", "tar", "gz", "bz2", "xz", "7z", "rar",
            "pdf", "ttf", "otf", "woff", "woff2",
            "mp3", "wav", "ogg", "flac", "mp4", "mkv", "mov", "avi",
            "db", "sqlite", "sqlite3", "bin", "exe", "elf", "pyc",
        )

        fun classifyFile(workspaceRoot: File, relativePath: String): EditorFileKind {
            val target = WorkspacePathGuard.resolveInside(workspaceRoot, relativePath)
            val ext = target.extension.lowercase()
            if (ext in IMAGE_EXTENSIONS) return EditorFileKind.IMAGE
            if (ext in KNOWN_BINARY_EXTENSIONS) return EditorFileKind.BINARY
            if (!target.exists() || target.isDirectory || target.length() == 0L) {
                return EditorFileKind.TEXT
            }
            val probe = ByteArray(4096)
            val read = runCatching {
                FileInputStream(target).use { it.read(probe) }
            }.getOrDefault(0)
            if (read <= 0) return EditorFileKind.TEXT

            var controlCount = 0
            for (i in 0 until read) {
                val b = probe[i].toInt() and 0xFF
                if (b == 0) return EditorFileKind.BINARY
                if (b < 0x20 && b != 0x09 && b != 0x0A && b != 0x0D && b != 0x0C) {
                    controlCount++
                }
            }
            return if (controlCount * 100 / read > 20) EditorFileKind.BINARY else EditorFileKind.TEXT
        }

        /**
         * Disambiguates tab labels when two or more open tabs share the same filename.
         */
        fun computeTabDisplayTitles(relativePaths: List<String>): Map<String, String> {
            val byFileName = relativePaths.groupBy { it.substringAfterLast('/') }
            val result = LinkedHashMap<String, String>(relativePaths.size)
            for (path in relativePaths) {
                val name = path.substringAfterLast('/')
                val siblings = byFileName[name].orEmpty()
                if (siblings.size <= 1) {
                    result[path] = name
                } else {
                    val parent = path.substringBeforeLast('/', "")
                    val candidate = if (parent.isNotEmpty()) {
                        val lastFolder = parent.substringAfterLast('/')
                        "$lastFolder/$name"
                    } else {
                        name
                    }
                    // If parent folder names also collide, fall back to the full relative path.
                    val collidesOnParent = siblings.count { other ->
                        val p = other.substringBeforeLast('/', "")
                        val c = if (p.isNotEmpty()) "${p.substringAfterLast('/')}/$name" else name
                        c == candidate
                    } > 1
                    result[path] = if (collidesOnParent) path else candidate
                }
            }
            return result
        }

        internal fun fuzzyScore(query: String, fileName: String, relativePath: String): Int {
            val q = query.lowercase()
            val nameLow = fileName.lowercase()
            val pathLow = relativePath.lowercase()
            if (nameLow == q) return 1000
            if (nameLow.startsWith(q)) return 800 - (nameLow.length - q.length).coerceAtMost(200)
            val nameSubIdx = nameLow.indexOf(q)
            if (nameSubIdx >= 0) return 600 - nameSubIdx
            val pathSubIdx = pathLow.indexOf(q)
            if (pathSubIdx >= 0) return 400 - pathSubIdx.coerceAtMost(200)

            // Subsequence match on filename first, then full path
            subsequenceScore(q, nameLow)?.let { return 250 + it }
            subsequenceScore(q, pathLow)?.let { return 100 + it }
            return 0
        }

        private fun subsequenceScore(needle: String, haystack: String): Int? {
            var ni = 0
            var consecutive = 0
            var bonus = 0
            for (hi in haystack.indices) {
                if (ni < needle.length && haystack[hi] == needle[ni]) {
                    ni++
                    consecutive++
                    if (hi == 0 || haystack[hi - 1] in charArrayOf('/', '_', '-', '.')) {
                        bonus += 10
                    }
                    bonus += consecutive * 3
                } else {
                    consecutive = 0
                }
            }
            return if (ni == needle.length) bonus.coerceAtLeast(1) else null
        }

        internal fun templateForFilename(filename: String): String {
            val ext = filename.substringAfterLast('.', "").lowercase()
            val stem = filename.substringBeforeLast('.').ifBlank { "Main" }
            return when (ext) {
                "kt" -> "fun main() {\n    println(\"Hello from $filename\")\n}\n"
                "java" -> "public class $stem {\n    public static void main(String[] args) {\n        System.out.println(\"Hello from $stem\");\n    }\n}\n"
                "py" -> "def main() -> None:\n    print(\"Hello from $filename\")\n\n\nif __name__ == \"__main__\":\n    main()\n"
                "js", "mjs" -> "export function main() {\n  console.log(\"Hello from $filename\");\n}\n"
                "ts" -> "export function main(): void {\n  console.log(\"Hello from $filename\");\n}\n"
                "html", "htm" -> "<!doctype html>\n<html lang=\"en\">\n<head>\n  <meta charset=\"utf-8\" />\n  <title>$stem</title>\n</head>\n<body>\n  <h1>$stem</h1>\n</body>\n</html>\n"
                "css" -> ":root {\n  color-scheme: light dark;\n}\n\nbody {\n  font-family: system-ui, sans-serif;\n}\n"
                "json" -> "{\n  \"name\": \"$stem\"\n}\n"
                "sh", "bash" -> "#!/usr/bin/env bash\nset -euo pipefail\n\necho \"Running $filename\"\n"
                "md", "markdown" -> "# $stem\n\n"
                "yaml", "yml" -> "name: $stem\n"
                "rs" -> "fn main() {\n    println!(\"Hello from $filename\");\n}\n"
                "go" -> "package main\n\nimport \"fmt\"\n\nfunc main() {\n\tfmt.Println(\"Hello from $filename\")\n}\n"
                else -> ""
            }
        }
    }
}
