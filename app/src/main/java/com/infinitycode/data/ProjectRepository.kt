package com.infinitycode.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.infinitycode.data.db.ProjectDao
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.data.db.ProjectTemplate
import com.infinitycode.engine.WorkspacePathGuard
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

enum class ProjectSortOrder(val label: String) {
    LAST_OPENED("Last opened"),
    NAME_ASC("Name A–Z"),
    NEWEST("Newest"),
}

data class TransferSummary(
    val filesCopied: Int,
    val bytesCopied: Long,
    val skippedSymlinks: Int = 0,
)

/**
 * Manages Projects persisted in Room with each project confined to a single workspace root
 * inside the active Linux rootfs (`/root/workspace/<slug>`), shared across Chat, Editor,
 * Terminal, File Manager, and Git.
 */
class ProjectRepository(
    private val projectDao: ProjectDao,
    private val workspaceBaseDirProvider: () -> File,
    private val rootfsDirProvider: () -> File,
) {
    val projectsFlow: Flow<List<ProjectEntity>> = projectDao.observeAll()

    suspend fun getAll(): List<ProjectEntity> = projectDao.getAll()

    suspend fun getById(id: String): ProjectEntity? = projectDao.getById(id)

    suspend fun createProject(
        name: String,
        template: ProjectTemplate,
        nowMs: Long = System.currentTimeMillis(),
    ): ProjectEntity = withContext(Dispatchers.IO) {
        val cleanedName = name.trim()
        require(cleanedName.isNotEmpty()) { "Project name cannot be empty." }
        val baseDir = WorkspacePathGuard.normalizeRoot(workspaceBaseDirProvider())
        WorkspacePathGuard.ensureFreeSpace(baseDir, 256L * 1024L)

        val slug = uniqueSlug(cleanedName, baseDir)
        val projectDir = WorkspacePathGuard.resolveInside(baseDir, slug)
        if (!projectDir.mkdirs() && !projectDir.exists()) {
            throw IOException("Failed to create project directory: ${projectDir.absolutePath}")
        }

        populateTemplateFiles(projectDir, cleanedName, template)
        val guestPath = WorkspacePathGuard.toGuestLinuxPath(rootfsDirProvider(), projectDir)
        val entity = ProjectEntity(
            id = "proj_" + UUID.randomUUID().toString(),
            name = cleanedName,
            slug = slug,
            hostRootPath = projectDir.canonicalPath,
            linuxGuestPath = guestPath,
            languageHint = detectLanguageHint(projectDir).ifBlank { template.languageHint },
            sourceType = if (template == ProjectTemplate.BLANK) "blank" else "template",
            createdAtMs = nowMs,
            lastOpenedAtMs = nowMs,
        )
        projectDao.upsert(entity)
        entity
    }

    /**
     * Explicit SAF -> Linux workspace import. Streams every file through ContentResolver into
     * a confined project folder inside the Linux workspace root, enforcing free-space checks
     * and rejecting traversal names.
     */
    suspend fun importProjectFromSaf(
        context: Context,
        treeUri: Uri,
        customName: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<ProjectEntity, TransferSummary> = withContext(Dispatchers.IO) {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Unable to access selected Android folder. Grant folder access and retry.")
        if (!rootDoc.exists() || !rootDoc.canRead()) {
            throw SecurityException("Permission denied reading selected Android folder.")
        }

        val folderName = (customName?.trim().takeUnless { it.isNullOrEmpty() })
            ?: rootDoc.name?.trim()?.takeUnless { it.isEmpty() }
            ?: "Imported Project"

        val baseDir = WorkspacePathGuard.normalizeRoot(workspaceBaseDirProvider())
        WorkspacePathGuard.ensureFreeSpace(baseDir, 1024L * 1024L)

        val slug = uniqueSlug(folderName, baseDir)
        val projectDir = WorkspacePathGuard.resolveInside(baseDir, slug)
        if (!projectDir.mkdirs() && !projectDir.exists()) {
            throw IOException("Could not create workspace folder for imported project.")
        }

        val summary = try {
            copyDocumentTreeIntoDirectory(context, rootDoc, projectDir, projectDir)
        } catch (t: Throwable) {
            projectDir.deleteRecursively()
            throw t
        }

        val guestPath = WorkspacePathGuard.toGuestLinuxPath(rootfsDirProvider(), projectDir)
        val entity = ProjectEntity(
            id = "proj_" + UUID.randomUUID().toString(),
            name = folderName,
            slug = slug,
            hostRootPath = projectDir.canonicalPath,
            linuxGuestPath = guestPath,
            languageHint = detectLanguageHint(projectDir),
            sourceType = "imported",
            createdAtMs = nowMs,
            lastOpenedAtMs = nowMs,
        )
        projectDao.upsert(entity)
        entity to summary
    }

    /**
     * Imports a local folder (useful for JVM tests and internal clones) into a confined project
     * root, blocking symlinks that escape the source directory and checking free space.
     */
    suspend fun importProjectFromHostDirectory(
        sourceDir: File,
        customName: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<ProjectEntity, TransferSummary> = withContext(Dispatchers.IO) {
        if (!sourceDir.exists() || !sourceDir.isDirectory) {
            throw IOException("Source folder does not exist: ${sourceDir.path}")
        }
        val folderName = customName?.trim()?.takeUnless { it.isEmpty() } ?: sourceDir.name
        val baseDir = WorkspacePathGuard.normalizeRoot(workspaceBaseDirProvider())
        val slug = uniqueSlug(folderName, baseDir)
        val projectDir = WorkspacePathGuard.resolveInside(baseDir, slug)
        projectDir.mkdirs()

        val summary = copyHostDirectorySafely(sourceDir, projectDir, projectDir)
        val guestPath = WorkspacePathGuard.toGuestLinuxPath(rootfsDirProvider(), projectDir)
        val entity = ProjectEntity(
            id = "proj_" + UUID.randomUUID().toString(),
            name = folderName,
            slug = slug,
            hostRootPath = projectDir.canonicalPath,
            linuxGuestPath = guestPath,
            languageHint = detectLanguageHint(projectDir),
            sourceType = "imported",
            createdAtMs = nowMs,
            lastOpenedAtMs = nowMs,
        )
        projectDao.upsert(entity)
        entity to summary
    }

    suspend fun renameProject(projectId: String, newName: String): ProjectEntity = withContext(Dispatchers.IO) {
        val cleanedName = newName.trim()
        require(cleanedName.isNotEmpty()) { "Project name cannot be empty." }
        val existing = projectDao.getById(projectId)
            ?: throw IOException("Project not found.")

        val baseDir = WorkspacePathGuard.normalizeRoot(workspaceBaseDirProvider())
        val currentDir = WorkspacePathGuard.requireInside(baseDir, File(existing.hostRootPath))
        val newSlug = uniqueSlug(cleanedName, baseDir, ignoreSlug = existing.slug)
        val targetDir = WorkspacePathGuard.resolveInside(baseDir, newSlug)

        val finalDir = if (currentDir.canonicalPath != targetDir.canonicalPath) {
            if (!currentDir.renameTo(targetDir)) {
                throw IOException("Failed to rename project folder on disk.")
            }
            targetDir
        } else {
            currentDir
        }

        val guestPath = WorkspacePathGuard.toGuestLinuxPath(rootfsDirProvider(), finalDir)
        val hint = detectLanguageHint(finalDir).ifBlank { existing.languageHint }
        projectDao.updateProjectLocation(
            id = existing.id,
            name = cleanedName,
            slug = newSlug,
            hostRootPath = finalDir.canonicalPath,
            linuxGuestPath = guestPath,
            languageHint = hint,
        )
        existing.copy(
            name = cleanedName,
            slug = newSlug,
            hostRootPath = finalDir.canonicalPath,
            linuxGuestPath = guestPath,
            languageHint = hint,
        )
    }

    suspend fun duplicateProject(
        projectId: String,
        newName: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): ProjectEntity = withContext(Dispatchers.IO) {
        val source = projectDao.getById(projectId)
            ?: throw IOException("Project not found.")
        val baseDir = WorkspacePathGuard.normalizeRoot(workspaceBaseDirProvider())
        val sourceDir = WorkspacePathGuard.requireInside(baseDir, File(source.hostRootPath))
        val copyName = newName?.trim()?.takeUnless { it.isEmpty() } ?: "${source.name} Copy"
        val slug = uniqueSlug(copyName, baseDir)
        val destDir = WorkspacePathGuard.resolveInside(baseDir, slug)
        destDir.mkdirs()

        try {
            copyHostDirectorySafely(sourceDir, destDir, destDir)
        } catch (t: Throwable) {
            destDir.deleteRecursively()
            throw t
        }

        val guestPath = WorkspacePathGuard.toGuestLinuxPath(rootfsDirProvider(), destDir)
        val duplicated = ProjectEntity(
            id = "proj_" + UUID.randomUUID().toString(),
            name = copyName,
            slug = slug,
            hostRootPath = destDir.canonicalPath,
            linuxGuestPath = guestPath,
            languageHint = detectLanguageHint(destDir).ifBlank { source.languageHint },
            sourceType = "duplicated",
            createdAtMs = nowMs,
            lastOpenedAtMs = nowMs,
        )
        projectDao.upsert(duplicated)
        duplicated
    }

    /**
     * Explicit Linux workspace -> SAF folder export. Creates a subfolder named after the project
     * inside [destinationTreeUri] and copies all regular confined files without following escaping symlinks.
     */
    suspend fun exportProjectToSaf(
        context: Context,
        projectId: String,
        destinationTreeUri: Uri,
    ): TransferSummary = withContext(Dispatchers.IO) {
        val project = projectDao.getById(projectId)
            ?: throw IOException("Project not found.")
        val baseDir = WorkspacePathGuard.normalizeRoot(workspaceBaseDirProvider())
        val projectDir = WorkspacePathGuard.requireInside(baseDir, File(project.hostRootPath))

        val destRoot = DocumentFile.fromTreeUri(context, destinationTreeUri)
            ?: throw IOException("Unable to open destination Android folder.")
        if (!destRoot.canWrite()) {
            throw SecurityException("Permission denied writing to destination Android folder.")
        }

        val exportFolderName = "${project.slug}-export"
        val existingSub = destRoot.findFile(exportFolderName)
        val targetFolder = existingSub?.takeIf { it.isDirectory }
            ?: destRoot.createDirectory(exportFolderName)
            ?: throw IOException("Could not create export folder '$exportFolderName' in Android storage.")

        exportHostDirectoryToDocumentTree(context, projectDir, projectDir, targetFolder)
    }

    suspend fun deleteProject(projectId: String) = withContext(Dispatchers.IO) {
        val existing = projectDao.getById(projectId) ?: return@withContext
        val baseDir = WorkspacePathGuard.normalizeRoot(workspaceBaseDirProvider())
        val dir = File(existing.hostRootPath)
        if (dir.exists()) {
            val confined = WorkspacePathGuard.requireInside(baseDir, dir)
            confined.deleteRecursively()
        }
        projectDao.deleteById(projectId)
    }

    suspend fun markOpened(projectId: String, nowMs: Long = System.currentTimeMillis()) {
        projectDao.touchLastOpened(projectId, nowMs)
    }

    /**
     * Validates that [relativePath] resolves strictly inside [project]'s workspace root.
     */
    fun resolveInsideProject(project: ProjectEntity, relativePath: String): File {
        return WorkspacePathGuard.resolveInside(File(project.hostRootPath), relativePath)
    }

    private suspend fun uniqueSlug(
        name: String,
        baseDir: File,
        ignoreSlug: String? = null,
    ): String {
        val baseSlug = name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifBlank { "project" }
            .take(40)

        var candidate = baseSlug
        var suffix = 2
        while (true) {
            if (candidate == ignoreSlug) return candidate
            val takenInDb = projectDao.getBySlug(candidate) != null
            val takenOnDisk = File(baseDir, candidate).exists()
            if (!takenInDb && !takenOnDisk) return candidate
            candidate = "$baseSlug-$suffix"
            suffix++
        }
    }

    private fun populateTemplateFiles(dir: File, projectName: String, template: ProjectTemplate) {
        fun writeSafe(relPath: String, content: String) {
            val file = WorkspacePathGuard.resolveInside(dir, relPath)
            file.parentFile?.mkdirs()
            file.writeText(content)
        }

        when (template) {
            ProjectTemplate.BLANK -> {
                writeSafe("README.md", "# $projectName\n\nCreated in Infinity Code.\n")
            }
            ProjectTemplate.PYTHON -> {
                writeSafe("README.md", "# $projectName\n\nRun with `python3 main.py`.\n")
                writeSafe(
                    "main.py",
                    """
                    def greet(name: str) -> str:
                        return f"Hello from {name}!"


                    if __name__ == "__main__":
                        print(greet("$projectName"))
                    """.trimIndent() + "\n"
                )
                writeSafe(
                    "tests/test_main.py",
                    """
                    from main import greet


                    def test_greet():
                        assert "$projectName" in greet("$projectName")
                    """.trimIndent() + "\n"
                )
            }
            ProjectTemplate.NODE_TS -> {
                writeSafe("README.md", "# $projectName\n\nRun with `node index.js`.\n")
                writeSafe(
                    "package.json",
                    """
                    {
                      "name": "${projectName.lowercase().replace(Regex("[^a-z0-9-]+"), "-")}",
                      "version": "0.1.0",
                      "private": true,
                      "main": "index.js",
                      "scripts": {
                        "start": "node index.js"
                      }
                    }
                    """.trimIndent() + "\n"
                )
                writeSafe(
                    "index.js",
                    """
                    function greet(name) {
                      return `Hello from ${'$'}{name}!`;
                    }

                    console.log(greet("$projectName"));
                    module.exports = { greet };
                    """.trimIndent() + "\n"
                )
            }
            ProjectTemplate.KOTLIN -> {
                writeSafe("README.md", "# $projectName\n\nKotlin starter workspace.\n")
                writeSafe(
                    "src/Main.kt",
                    """
                    fun greet(name: String): String = "Hello from ${'$'}name!"

                    fun main() {
                        println(greet("$projectName"))
                    }
                    """.trimIndent() + "\n"
                )
            }
            ProjectTemplate.WEB -> {
                writeSafe(
                    "index.html",
                    """
                    <!doctype html>
                    <html lang="en">
                    <head>
                      <meta charset="utf-8" />
                      <meta name="viewport" content="width=device-width, initial-scale=1" />
                      <title>$projectName</title>
                      <link rel="stylesheet" href="styles.css" />
                    </head>
                    <body>
                      <main>
                        <h1>$projectName</h1>
                        <p id="status">Ready in Infinity Code.</p>
                      </main>
                      <script src="app.js"></script>
                    </body>
                    </html>
                    """.trimIndent() + "\n"
                )
                writeSafe(
                    "styles.css",
                    """
                    body {
                      font-family: system-ui, sans-serif;
                      margin: 2rem;
                      background: #faf9f6;
                      color: #18181b;
                    }
                    """.trimIndent() + "\n"
                )
                writeSafe(
                    "app.js",
                    "document.getElementById('status').textContent = 'Running $projectName';\n"
                )
            }
            ProjectTemplate.SHELL -> {
                writeSafe("README.md", "# $projectName\n\nRun with `sh run.sh`.\n")
                val script = WorkspacePathGuard.resolveInside(dir, "run.sh")
                script.writeText("#!/bin/sh\nset -eu\necho \"Hello from $projectName\"\n")
                script.setExecutable(true, false)
            }
        }
    }

    private fun copyDocumentTreeIntoDirectory(
        context: Context,
        srcDoc: DocumentFile,
        destDir: File,
        workspaceRoot: File,
    ): TransferSummary {
        var filesCopied = 0
        var bytesCopied = 0L

        for (child in srcDoc.listFiles()) {
            val rawName = child.name ?: continue
            val safeName = WorkspacePathGuard.validateEntryName(rawName)
            val destChild = WorkspacePathGuard.resolveInside(workspaceRoot, File(destDir, safeName).path)
            if (child.isDirectory) {
                destChild.mkdirs()
                val sub = copyDocumentTreeIntoDirectory(context, child, destChild, workspaceRoot)
                filesCopied += sub.filesCopied
                bytesCopied += sub.bytesCopied
            } else if (child.isFile) {
                val expectedSize = child.length().coerceAtLeast(0L)
                WorkspacePathGuard.ensureFreeSpace(workspaceRoot, expectedSize)
                context.contentResolver.openInputStream(child.uri)?.use { input ->
                    destChild.outputStream().use { output ->
                        bytesCopied += input.copyTo(output, bufferSize = 32 * 1024)
                    }
                } ?: throw IOException("Could not open Android document: $safeName")
                filesCopied++
            }
        }
        return TransferSummary(filesCopied = filesCopied, bytesCopied = bytesCopied)
    }

    private fun copyHostDirectorySafely(
        srcDir: File,
        destDir: File,
        workspaceRoot: File,
    ): TransferSummary {
        var filesCopied = 0
        var bytesCopied = 0L
        var skippedSymlinks = 0

        val children = srcDir.listFiles() ?: return TransferSummary(0, 0L, 0)
        for (child in children) {
            if (WorkspacePathGuard.isSymlink(child)) {
                skippedSymlinks++
                continue
            }
            val safeName = WorkspacePathGuard.validateEntryName(child.name)
            val destChild = WorkspacePathGuard.resolveInside(workspaceRoot, File(destDir, safeName).path)
            if (child.isDirectory) {
                destChild.mkdirs()
                val sub = copyHostDirectorySafely(child, destChild, workspaceRoot)
                filesCopied += sub.filesCopied
                bytesCopied += sub.bytesCopied
                skippedSymlinks += sub.skippedSymlinks
            } else if (child.isFile) {
                WorkspacePathGuard.ensureFreeSpace(workspaceRoot, child.length())
                child.inputStream().use { input ->
                    destChild.outputStream().use { output ->
                        bytesCopied += input.copyTo(output, bufferSize = 32 * 1024)
                    }
                }
                filesCopied++
            }
        }
        return TransferSummary(filesCopied, bytesCopied, skippedSymlinks)
    }

    private fun exportHostDirectoryToDocumentTree(
        context: Context,
        srcDir: File,
        workspaceRoot: File,
        destFolder: DocumentFile,
    ): TransferSummary {
        var filesCopied = 0
        var bytesCopied = 0L
        var skippedSymlinks = 0

        val children = srcDir.listFiles() ?: return TransferSummary(0, 0L, 0)
        for (child in children) {
            if (WorkspacePathGuard.isSymlink(child)) {
                skippedSymlinks++
                continue
            }
            val confined = WorkspacePathGuard.requireInside(workspaceRoot, child)
            if (confined.isDirectory) {
                val subDoc = destFolder.findFile(confined.name)?.takeIf { it.isDirectory }
                    ?: destFolder.createDirectory(confined.name)
                    ?: throw IOException("Failed to create export folder '${confined.name}'.")
                val sub = exportHostDirectoryToDocumentTree(context, confined, workspaceRoot, subDoc)
                filesCopied += sub.filesCopied
                bytesCopied += sub.bytesCopied
                skippedSymlinks += sub.skippedSymlinks
            } else if (confined.isFile) {
                destFolder.findFile(confined.name)?.delete()
                val docFile = destFolder.createFile("application/octet-stream", confined.name)
                    ?: throw IOException("Failed to create export file '${confined.name}'.")
                confined.inputStream().use { input ->
                    context.contentResolver.openOutputStream(docFile.uri, "wt")?.use { output ->
                        bytesCopied += input.copyTo(output, bufferSize = 32 * 1024)
                    } ?: throw IOException("Could not open output stream for '${confined.name}'.")
                }
                filesCopied++
            }
        }
        return TransferSummary(filesCopied, bytesCopied, skippedSymlinks)
    }

    companion object {
        fun detectLanguageHint(projectDir: File): String {
            if (!projectDir.exists() || !projectDir.isDirectory) return "Plain Text"
            val counts = mutableMapOf<String, Int>()
            val queue = ArrayDeque<Pair<File, Int>>()
            queue.add(projectDir to 0)
            var scanned = 0
            while (queue.isNotEmpty() && scanned < 200) {
                val (dir, depth) = queue.removeFirst()
                val items = dir.listFiles() ?: continue
                for (item in items) {
                    if (WorkspacePathGuard.isSymlink(item)) continue
                    if (item.isDirectory) {
                        if (depth < 3 && item.name !in setOf(".git", "node_modules", "build", ".venv", "__pycache__")) {
                            queue.add(item to depth + 1)
                        }
                    } else {
                        scanned++
                        val lang = when (item.extension.lowercase()) {
                            "kt", "kts" -> "Kotlin"
                            "java" -> "Java"
                            "py" -> "Python"
                            "ts", "tsx" -> "TypeScript"
                            "js", "jsx", "mjs" -> "JavaScript"
                            "rs" -> "Rust"
                            "go" -> "Go"
                            "c", "h", "cpp", "hpp", "cc" -> "C/C++"
                            "sh", "bash", "zsh" -> "Shell"
                            "html", "css" -> "Web"
                            "json", "yaml", "yml", "toml" -> "Config"
                            else -> null
                        }
                        if (lang != null) counts[lang] = (counts[lang] ?: 0) + 1
                    }
                }
            }
            return counts.maxByOrNull { it.value }?.key ?: "Plain Text"
        }
    }
}
