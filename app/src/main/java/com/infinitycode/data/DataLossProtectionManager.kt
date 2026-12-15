package com.infinitycode.data

import android.content.Context
import android.net.Uri
import android.os.Build
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.engine.LinuxEnvironmentManager
import com.infinitycode.engine.WorkspacePathGuard
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.PersistedInstallState
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class DistroDataSummary(
    val distro: LinuxDistro,
    val rootfsPath: String,
    val workspacePath: String,
    val rootfsExists: Boolean,
    val rootfsBytes: Long,
    val projectCount: Int,
    val projectNames: List<String>,
    val projectsBytes: Long,
)

data class DataLossInventory(
    val selectedDistro: LinuxDistro = LinuxDistro.UBUNTU_24_04,
    val rootfsPath: String = "",
    val workspacePath: String = "",
    val totalRootfsBytes: Long = 0L,
    val totalProjectCount: Int = 0,
    val projectNames: List<String> = emptyList(),
    val totalProjectsBytes: Long = 0L,
    val savedProviderKeysCount: Int = 0,
    val chatSessionsCount: Int = 0,
    val mcpServersCount: Int = 0,
    val pluginsCount: Int = 0,
    val freeDeviceBytes: Long = 0L,
    val perDistro: Map<LinuxDistro, DistroDataSummary> = emptyMap(),
) {
    fun summaryFor(distro: LinuxDistro): DistroDataSummary? = perDistro[distro]
}

data class ProjectsZipExportResult(
    val success: Boolean,
    val projectsExported: Int = 0,
    val filesExported: Int = 0,
    val skippedEntries: Int = 0,
    val zipBytes: Long = 0L,
    val error: String? = null,
)

enum class SuspiciousStartupKind {
    ORPHANED_FILES_WITH_UNINITIALIZED_STATE,
    MISSING_ROOTFS_WITH_INITIALIZED_STATE,
}

data class SuspiciousStartupNotice(
    val kind: SuspiciousStartupKind,
    val title: String,
    val message: String,
    val detectedPaths: List<String>,
    val orphanedBytes: Long,
    val orphanedProjectsCount: Int,
    val signature: String,
)

/**
 * Computes real on-disk storage/project inventories, exports ONLY `/root/workspace` project
 * folders to a user-selected SAF `.zip` archive, and detects suspicious startup states such as
 * orphaned Linux directories when install preferences were wiped.
 */
object DataLossProtectionManager {

    private const val MAX_EXPORT_FILES = 100_000
    private const val MAX_EXPORT_DEPTH = 48
    private const val STREAM_BUFFER_BYTES = 16 * 1024

    fun defaultExportFilename(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(nowMs))
        return "infinity-code-projects-$stamp.zip"
    }

    fun inspectInventory(
        filesDir: File,
        selectedDistro: LinuxDistro,
        savedProviderKeysCount: Int,
        chatSessionsCount: Int,
        mcpServersCount: Int,
        pluginsCount: Int,
        freeDeviceBytes: Long = WorkspacePathGuard.availableBytes(filesDir) ?: 0L,
    ): DataLossInventory {
        val perDistro = LinkedHashMap<LinuxDistro, DistroDataSummary>()
        var totalRootfsBytes = 0L
        var totalProjectCount = 0
        var totalProjectsBytes = 0L
        val allProjectNames = mutableListOf<String>()

        LinuxDistro.entries.forEach { distro ->
            val rootfs = File(filesDir, distro.rootfsDirName)
            val workspace = File(rootfs, "root/workspace")
            val rootfsExists = rootfs.exists() && rootfs.isDirectory
            val rootfsBytes = if (rootfsExists) {
                LinuxEnvironmentManager.computeDirectoryBytesSafe(rootfs)
            } else {
                0L
            }
            val projectEntries = listWorkspaceProjectEntries(workspace)
            val projectNames = projectEntries.map { it.name }.sorted()
            val projectsBytes = if (workspace.exists() && workspace.isDirectory) {
                LinuxEnvironmentManager.computeDirectoryBytesSafe(workspace)
            } else {
                0L
            }

            perDistro[distro] = DistroDataSummary(
                distro = distro,
                rootfsPath = rootfs.absolutePath,
                workspacePath = workspace.absolutePath,
                rootfsExists = rootfsExists,
                rootfsBytes = rootfsBytes,
                projectCount = projectNames.size,
                projectNames = projectNames,
                projectsBytes = projectsBytes,
            )

            totalRootfsBytes += rootfsBytes
            totalProjectCount += projectNames.size
            totalProjectsBytes += projectsBytes
            allProjectNames.addAll(projectNames)
        }

        val activeSummary = perDistro[selectedDistro]
        return DataLossInventory(
            selectedDistro = selectedDistro,
            rootfsPath = activeSummary?.rootfsPath ?: File(filesDir, selectedDistro.rootfsDirName).absolutePath,
            workspacePath = activeSummary?.workspacePath
                ?: File(File(filesDir, selectedDistro.rootfsDirName), "root/workspace").absolutePath,
            totalRootfsBytes = totalRootfsBytes,
            totalProjectCount = totalProjectCount,
            projectNames = allProjectNames.distinct().sorted(),
            totalProjectsBytes = totalProjectsBytes,
            savedProviderKeysCount = savedProviderKeysCount,
            chatSessionsCount = chatSessionsCount,
            mcpServersCount = mcpServersCount,
            pluginsCount = pluginsCount,
            freeDeviceBytes = freeDeviceBytes,
            perDistro = perDistro,
        )
    }

    /**
     * Detects startup states inconsistent with persisted install flags:
     * 1. Install directories (rootfs or `/root/workspace` files) exist on disk while preferences
     *    say Linux is uninitialized — consistent with a partial "Clear data" or wiped preferences
     *    leaving orphaned files behind.
     * 2. Preferences say Linux is installed, yet the active rootfs directory is missing or wiped.
     */
    fun detectSuspiciousStartupState(
        filesDir: File,
        persistedState: PersistedInstallState,
    ): SuspiciousStartupNotice? {
        if (!persistedState.isLoaded) return null

        val inspected = LinuxDistro.entries.map { distro ->
            val rootfs = File(filesDir, distro.rootfsDirName)
            val workspace = File(rootfs, "root/workspace")
            val exists = rootfs.exists() && rootfs.isDirectory
            val childrenCount = if (exists) rootfs.listFiles()?.size ?: 0 else 0
            val bytes = if (exists && childrenCount > 0) {
                LinuxEnvironmentManager.computeDirectoryBytesSafe(rootfs)
            } else {
                0L
            }
            val projects = listWorkspaceProjectEntries(workspace)
            Triple(distro, rootfs, Triple(bytes, projects.size, childrenCount))
        }

        val populatedRoots = inspected.filter { (_, _, stats) ->
            stats.first > 0L || stats.second > 0 || stats.third > 0
        }

        // Case 1: Preferences show uninitialized, yet rootfs/workspace directories exist on disk.
        if (!persistedState.linuxInstalled && !persistedState.setupComplete && populatedRoots.isNotEmpty()) {
            val totalOrphanBytes = populatedRoots.sumOf { it.third.first }
            val totalOrphanProjects = populatedRoots.sumOf { it.third.second }
            val paths = populatedRoots.map { it.second.absolutePath }
            val sizeLabel = DevicePreflightChecker.formatBytes(totalOrphanBytes)
            val projectPhrase = when (totalOrphanProjects) {
                0 -> "no detected project folders"
                1 -> "1 project folder"
                else -> "$totalOrphanProjects project folders"
            }
            val signature = "orphaned:${paths.sorted().joinToString("|")}:$totalOrphanProjects:${totalOrphanBytes / (1024L * 64L)}"
            return SuspiciousStartupNotice(
                kind = SuspiciousStartupKind.ORPHANED_FILES_WITH_UNINITIALIZED_STATE,
                title = "Existing Linux files found after reset",
                message = "Infinity Code started in an uninitialized state (as happens after clearing app preferences or an incomplete reset), " +
                    "but found $sizeLabel on disk with $projectPhrase. Export your projects before reinstalling so nothing is overwritten.",
                detectedPaths = paths,
                orphanedBytes = totalOrphanBytes,
                orphanedProjectsCount = totalOrphanProjects,
                signature = signature,
            )
        }

        // Case 2: Preferences claim Linux is installed, yet active rootfs is missing or empty.
        if (persistedState.linuxInstalled) {
            val activeRootfs = File(filesDir, persistedState.selectedDistro.rootfsDirName)
            val hasCoreFiles = File(activeRootfs, "bin/sh").exists() ||
                File(activeRootfs, "bin/bash").exists() ||
                File(activeRootfs, "bin/ash").exists() ||
                File(activeRootfs, "etc/os-release").exists()
            if (!activeRootfs.exists() || !hasCoreFiles) {
                val signature = "missing:${persistedState.selectedDistro.id}:${activeRootfs.absolutePath}"
                return SuspiciousStartupNotice(
                    kind = SuspiciousStartupKind.MISSING_ROOTFS_WITH_INITIALIZED_STATE,
                    title = "Linux environment files are missing",
                    message = "App settings show ${persistedState.selectedDistro.displayName} was installed, but its rootfs at " +
                        "${activeRootfs.absolutePath} is missing or incomplete. This can occur after storage cleanup or interrupted app data removal.",
                    detectedPaths = listOf(activeRootfs.absolutePath),
                    orphanedBytes = 0L,
                    orphanedProjectsCount = 0,
                    signature = signature,
                )
            }
        }

        return null
    }

    /**
     * Exports ONLY project folders inside `/root/workspace` across installed distributions to a
     * user-selected SAF `.zip` URI. Never zips the Linux OS rootfs (`/bin`, `/usr`, `/etc`, etc.).
     */
    fun exportProjectsToSafUri(
        context: Context,
        destinationUri: Uri,
        filesDir: File,
        selectedDistro: LinuxDistro,
        onProgress: ((filesExported: Int, currentEntry: String) -> Unit)? = null,
    ): ProjectsZipExportResult {
        val workspaces = collectNonEmptyWorkspaces(filesDir, selectedDistro)
        if (workspaces.isEmpty()) {
            return ProjectsZipExportResult(
                success = false,
                error = "No project folders were found under /root/workspace to export.",
            )
        }
        return try {
            val rawStream = context.contentResolver.openOutputStream(destinationUri, "w")
                ?: return ProjectsZipExportResult(
                    success = false,
                    error = "Could not open the selected destination file for writing.",
                )
            rawStream.use { out ->
                exportProjectsToZipStream(
                    workspaces = workspaces,
                    outputStream = out,
                    onProgress = onProgress,
                )
            }
        } catch (t: Throwable) {
            ProjectsZipExportResult(
                success = false,
                error = "Project export failed: ${t.message ?: t.javaClass.simpleName}",
            )
        }
    }

    /**
     * Pure JVM-testable ZIP exporter. Zips ONLY entries inside the provided workspace directories
     * (`/root/workspace`), skipping symlinks and non-regular files and rejecting unsafe paths.
     */
    fun exportProjectsToZipStream(
        workspaces: List<Pair<String, File>>,
        outputStream: OutputStream,
        onProgress: ((filesExported: Int, currentEntry: String) -> Unit)? = null,
    ): ProjectsZipExportResult {
        val nonEmptyWorkspaces = workspaces.filter { (_, dir) ->
            dir.exists() && dir.isDirectory && listWorkspaceProjectEntries(dir).isNotEmpty()
        }
        if (nonEmptyWorkspaces.isEmpty()) {
            return ProjectsZipExportResult(
                success = false,
                error = "No project files or folders found in workspace.",
            )
        }

        val includeDistroPrefix = nonEmptyWorkspaces.size > 1
        val countingOut = CountingOutputStream(BufferedOutputStream(outputStream, STREAM_BUFFER_BYTES))
        var projectsExported = 0
        var filesExported = 0
        var skippedEntries = 0
        val buffer = ByteArray(STREAM_BUFFER_BYTES)

        try {
            ZipOutputStream(countingOut).use { zos ->
                for ((distroId, workspaceDir) in nonEmptyWorkspaces) {
                    val canonicalWorkspace = workspaceDir.canonicalFile
                    val topEntries = listWorkspaceProjectEntries(workspaceDir)
                    val prefix = if (includeDistroPrefix) "${sanitizeZipSegment(distroId)}/" else ""

                    for (topEntry in topEntries) {
                        if (isSymbolicLinkSafe(topEntry)) {
                            skippedEntries++
                            continue
                        }
                        projectsExported++
                        val result = writeEntryRecursive(
                            rootCanonical = canonicalWorkspace,
                            file = topEntry,
                            relativePrefix = prefix + sanitizeZipSegment(topEntry.name),
                            depth = 0,
                            zos = zos,
                            buffer = buffer,
                            currentFileCount = filesExported,
                            onProgress = onProgress,
                        )
                        filesExported = result.first
                        skippedEntries += result.second
                    }
                }
            }
        } catch (e: IOException) {
            return ProjectsZipExportResult(
                success = false,
                projectsExported = projectsExported,
                filesExported = filesExported,
                skippedEntries = skippedEntries,
                zipBytes = countingOut.bytesWritten,
                error = e.message ?: "I/O error while writing ZIP archive.",
            )
        }

        return ProjectsZipExportResult(
            success = true,
            projectsExported = projectsExported,
            filesExported = filesExported,
            skippedEntries = skippedEntries,
            zipBytes = countingOut.bytesWritten,
        )
    }

    internal fun collectNonEmptyWorkspaces(
        filesDir: File,
        selectedDistro: LinuxDistro,
    ): List<Pair<String, File>> {
        val orderedDistros = buildList {
            add(selectedDistro)
            LinuxDistro.entries.filter { it != selectedDistro }.forEach { add(it) }
        }
        return orderedDistros.mapNotNull { distro ->
            val workspace = File(File(filesDir, distro.rootfsDirName), "root/workspace")
            if (workspace.exists() && workspace.isDirectory && listWorkspaceProjectEntries(workspace).isNotEmpty()) {
                distro.id to workspace
            } else {
                null
            }
        }
    }

    internal fun listWorkspaceProjectEntries(workspaceDir: File): List<File> {
        if (!workspaceDir.exists() || !workspaceDir.isDirectory) return emptyList()
        return workspaceDir.listFiles()
            ?.filter { child ->
                val name = child.name
                name.isNotBlank() &&
                    name != "." &&
                    name != ".." &&
                    !name.startsWith(".infinity_tmp") &&
                    !isSymbolicLinkSafe(child)
            }
            ?.sortedBy { it.name.lowercase(Locale.US) }
            .orEmpty()
    }

    private fun writeEntryRecursive(
        rootCanonical: File,
        file: File,
        relativePrefix: String,
        depth: Int,
        zos: ZipOutputStream,
        buffer: ByteArray,
        currentFileCount: Int,
        onProgress: ((Int, String) -> Unit)?,
    ): Pair<Int, Int> {
        if (depth > MAX_EXPORT_DEPTH || currentFileCount >= MAX_EXPORT_FILES) {
            return currentFileCount to 1
        }
        if (isSymbolicLinkSafe(file)) {
            return currentFileCount to 1
        }
        // Verify canonical containment inside /root/workspace so symlinks/mounts cannot escape into rootfs.
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return currentFileCount to 1
        val rootPath = rootCanonical.path
        val canonicalPath = canonical.path
        if (canonicalPath != rootPath && !canonicalPath.startsWith("$rootPath${File.separator}")) {
            return currentFileCount to 1
        }

        val normalizedEntry = normalizeZipPath(relativePrefix)
        if (normalizedEntry.isEmpty()) return currentFileCount to 1

        var filesCount = currentFileCount
        var skipped = 0

        if (file.isDirectory) {
            val children = file.listFiles()?.sortedBy { it.name.lowercase(Locale.US) }.orEmpty()
            if (children.isEmpty()) {
                val dirEntry = ZipEntry("$normalizedEntry/").apply {
                    time = file.lastModified().coerceAtLeast(0L)
                }
                zos.putNextEntry(dirEntry)
                zos.closeEntry()
            } else {
                for (child in children) {
                    if (filesCount >= MAX_EXPORT_FILES) {
                        skipped++
                        continue
                    }
                    val childRel = "$normalizedEntry/${sanitizeZipSegment(child.name)}"
                    val (nextFiles, childSkipped) = writeEntryRecursive(
                        rootCanonical = rootCanonical,
                        file = child,
                        relativePrefix = childRel,
                        depth = depth + 1,
                        zos = zos,
                        buffer = buffer,
                        currentFileCount = filesCount,
                        onProgress = onProgress,
                    )
                    filesCount = nextFiles
                    skipped += childSkipped
                }
            }
        } else if (file.isFile) {
            val zipEntry = ZipEntry(normalizedEntry).apply {
                time = file.lastModified().coerceAtLeast(0L)
                size = file.length().coerceAtLeast(0L)
            }
            zos.putNextEntry(zipEntry)
            BufferedInputStream(FileInputStream(file), STREAM_BUFFER_BYTES).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    zos.write(buffer, 0, read)
                }
            }
            zos.closeEntry()
            filesCount++
            if (filesCount == 1 || filesCount % 10 == 0) {
                onProgress?.invoke(filesCount, normalizedEntry)
            }
        } else {
            skipped++
        }

        return filesCount to skipped
    }

    private fun isSymbolicLinkSafe(file: File): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Files.isSymbolicLink(file.toPath())
            } else {
                val parentCanonical = file.parentFile?.canonicalFile ?: return false
                val fileWithCanonicalParent = File(parentCanonical, file.name)
                fileWithCanonicalParent.canonicalFile != fileWithCanonicalParent.absoluteFile
            }
        } catch (_: Throwable) {
            true
        }
    }

    private fun sanitizeZipSegment(raw: String): String {
        val cleaned = raw.replace('\\', '_').replace('/', '_').trim()
        return when {
            cleaned.isEmpty() || cleaned == "." || cleaned == ".." -> "_"
            else -> cleaned
        }
    }

    private fun normalizeZipPath(raw: String): String {
        val parts = raw.split('/').filter { it.isNotBlank() && it != "." && it != ".." }
        return parts.joinToString("/")
    }

    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            bytesWritten += len
        }
    }
}
