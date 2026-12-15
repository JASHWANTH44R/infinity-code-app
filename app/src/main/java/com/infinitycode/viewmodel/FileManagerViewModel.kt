package com.infinitycode.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.engine.AndroidDocItem
import com.infinitycode.engine.FileManagerEngine
import com.infinitycode.engine.FileManagerTab
import com.infinitycode.engine.FilePreviewResult
import com.infinitycode.engine.LinuxFileItem
import com.infinitycode.engine.WorkspacePathGuard
import com.infinitycode.model.ApprovedAndroidFolder
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FileManagerUiState(
    val activeTab: FileManagerTab = FileManagerTab.LINUX_PROJECT,
    val showHidden: Boolean = false,
    val searchQuery: String = "",
    val searchContents: Boolean = false,
    val isLoading: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    // Linux Project tab state
    val project: ProjectEntity? = null,
    val linuxRelativeDir: String = "",
    val linuxItems: List<LinuxFileItem> = emptyList(),
    val freeStorageMb: Long? = null,
    // Android SAF tab state
    val approvedFolders: List<ApprovedAndroidFolder> = emptyList(),
    val activeAndroidRoot: ApprovedAndroidFolder? = null,
    val androidBreadcrumbs: List<Pair<String, String>> = emptyList(), // (uri, label)
    val androidItems: List<AndroidDocItem> = emptyList(),
    // Text preview modal
    val preview: FilePreviewResult? = null,
    val previewLinuxRelativePath: String? = null,
)

class FileManagerViewModel(application: Application) : AndroidViewModel(application) {

    private val engine = FileManagerEngine()
    private val prefsRepo = InstallPreferencesRepository(application)

    private val _uiState = MutableStateFlow(FileManagerUiState())
    val uiState: StateFlow<FileManagerUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            prefsRepo.stateFlow.collect { prefs ->
                if (prefs.isLoaded) {
                    val folders = prefs.approvedAndroidFolders
                    val currentRoot = _uiState.value.activeAndroidRoot
                    val resolvedRoot = folders.firstOrNull { it.uri == currentRoot?.uri } ?: folders.firstOrNull()
                    _uiState.update { state ->
                        state.copy(
                            approvedFolders = folders,
                            activeAndroidRoot = resolvedRoot,
                        )
                    }
                    if (resolvedRoot != null && _uiState.value.androidBreadcrumbs.isEmpty()) {
                        openAndroidFolderRoot(resolvedRoot)
                    }
                }
            }
        }
    }

    fun bindProject(project: ProjectEntity?) {
        val changed = _uiState.value.project?.id != project?.id
        _uiState.update {
            it.copy(
                project = project,
                linuxRelativeDir = if (changed) "" else it.linuxRelativeDir,
            )
        }
        if (project != null) {
            refreshLinux()
        } else {
            _uiState.update { it.copy(linuxItems = emptyList()) }
        }
    }

    fun setTab(tab: FileManagerTab) {
        _uiState.update { it.copy(activeTab = tab, errorMessage = null) }
        if (tab == FileManagerTab.LINUX_PROJECT) refreshLinux() else refreshAndroid()
    }

    fun toggleShowHidden() {
        _uiState.update { it.copy(showHidden = !it.showHidden) }
        refreshActiveTab()
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        refreshActiveTab()
    }

    fun toggleSearchContents() {
        _uiState.update { it.copy(searchContents = !it.searchContents) }
        if (_uiState.value.searchQuery.isNotBlank()) refreshActiveTab()
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    fun closePreview() {
        _uiState.update { it.copy(preview = null, previewLinuxRelativePath = null) }
    }

    fun refreshActiveTab() {
        if (_uiState.value.activeTab == FileManagerTab.LINUX_PROJECT) refreshLinux() else refreshAndroid()
    }

    // -------------------------------------------------------------------------
    // Linux Project Navigation & Operations
    // -------------------------------------------------------------------------

    fun navigateLinuxTo(relativeDir: String) {
        _uiState.update { it.copy(linuxRelativeDir = relativeDir, searchQuery = "", errorMessage = null) }
        refreshLinux()
    }

    fun navigateLinuxUp() {
        val current = _uiState.value.linuxRelativeDir
        if (current.isEmpty()) return
        val parent = current.substringBeforeLast('/', "")
        navigateLinuxTo(parent)
    }

    fun refreshLinux() {
        val proj = _uiState.value.project ?: return
        val root = File(proj.hostRootPath)
        val rel = _uiState.value.linuxRelativeDir
        val query = _uiState.value.searchQuery.trim()
        val searchContents = _uiState.value.searchContents
        val showHidden = _uiState.value.showHidden

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val freeMb = WorkspacePathGuard.availableBytes(root)?.div(1024L * 1024L)
                val items = if (query.isNotEmpty()) {
                    engine.searchLinuxFiles(root, query, searchContents, showHidden)
                } else {
                    engine.listLinuxDirectory(root, rel, showHidden)
                }
                _uiState.update {
                    it.copy(isLoading = false, linuxItems = items, freeStorageMb = freeMb)
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = t.message ?: "Failed to read Linux folder.")
                }
            }
        }
    }

    fun createLinuxEntry(name: String, isDirectory: Boolean) {
        val proj = _uiState.value.project ?: return
        viewModelScope.launch {
            try {
                engine.createLinuxEntry(File(proj.hostRootPath), _uiState.value.linuxRelativeDir, name, isDirectory)
                _uiState.update { it.copy(statusMessage = "Created $name") }
                refreshLinux()
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Could not create entry.") }
            }
        }
    }

    fun renameLinuxEntry(relativePath: String, newName: String) {
        val proj = _uiState.value.project ?: return
        viewModelScope.launch {
            try {
                engine.renameLinuxEntry(File(proj.hostRootPath), relativePath, newName)
                _uiState.update { it.copy(statusMessage = "Renamed to $newName") }
                refreshLinux()
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Rename failed.") }
            }
        }
    }

    fun copyOrMoveLinuxEntry(sourceRelativePath: String, destRelativeDir: String, move: Boolean) {
        val proj = _uiState.value.project ?: return
        viewModelScope.launch {
            try {
                engine.copyOrMoveLinuxEntry(File(proj.hostRootPath), sourceRelativePath, destRelativeDir, move)
                _uiState.update { it.copy(statusMessage = if (move) "Moved item." else "Copied item.") }
                refreshLinux()
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Transfer failed.") }
            }
        }
    }

    fun deleteLinuxEntry(relativePath: String) {
        val proj = _uiState.value.project ?: return
        viewModelScope.launch {
            try {
                engine.deleteLinuxEntry(File(proj.hostRootPath), relativePath)
                _uiState.update { it.copy(statusMessage = "Deleted.") }
                refreshLinux()
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Delete failed.") }
            }
        }
    }

    fun previewLinuxFile(relativePath: String) {
        val proj = _uiState.value.project ?: return
        viewModelScope.launch {
            try {
                val res = engine.previewLinuxFile(File(proj.hostRootPath), relativePath)
                _uiState.update { it.copy(preview = res, previewLinuxRelativePath = relativePath) }
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Preview failed.") }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Android SAF Folder Approval, Navigation & Bridge
    // -------------------------------------------------------------------------

    fun approveAndroidFolder(treeUri: Uri) {
        val ctx = getApplication<Application>()
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val doc = DocumentFile.fromTreeUri(ctx, treeUri)
        val label = doc?.name?.ifBlank { null }
            ?: treeUri.lastPathSegment?.substringAfterLast(':')?.ifBlank { treeUri.toString() }
            ?: treeUri.toString()
        val folder = ApprovedAndroidFolder(uri = treeUri.toString(), label = label)
        viewModelScope.launch {
            prefsRepo.addApprovedAndroidFolder(folder)
            openAndroidFolderRoot(folder)
        }
    }

    fun removeApprovedAndroidFolder(uri: String) {
        viewModelScope.launch {
            prefsRepo.removeApprovedAndroidFolder(uri)
            _uiState.update { it.copy(androidBreadcrumbs = emptyList(), androidItems = emptyList()) }
        }
    }

    fun openAndroidFolderRoot(folder: ApprovedAndroidFolder) {
        _uiState.update {
            it.copy(
                activeAndroidRoot = folder,
                androidBreadcrumbs = listOf(folder.uri to folder.label),
                searchQuery = "",
                errorMessage = null,
            )
        }
        refreshAndroid()
    }

    fun navigateAndroidInto(doc: AndroidDocItem) {
        if (!doc.isDirectory) {
            previewAndroidDoc(doc)
            return
        }
        _uiState.update {
            it.copy(
                androidBreadcrumbs = it.androidBreadcrumbs + (doc.uriString to doc.name),
                searchQuery = "",
                errorMessage = null,
            )
        }
        refreshAndroid()
    }

    fun navigateAndroidUp() {
        val crumbs = _uiState.value.androidBreadcrumbs
        if (crumbs.size <= 1) return
        _uiState.update { it.copy(androidBreadcrumbs = crumbs.dropLast(1), searchQuery = "") }
        refreshAndroid()
    }

    fun refreshAndroid() {
        val currentUriStr = _uiState.value.androidBreadcrumbs.lastOrNull()?.first
            ?: _uiState.value.activeAndroidRoot?.uri
            ?: return
        val ctx = getApplication<Application>()
        val query = _uiState.value.searchQuery.trim()
        val searchContents = _uiState.value.searchContents
        val showHidden = _uiState.value.showHidden

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val uri = Uri.parse(currentUriStr)
                val items = if (query.isNotEmpty()) {
                    engine.searchAndroidDirectory(ctx, uri, query, searchContents, showHidden)
                } else {
                    engine.listAndroidDirectory(ctx, uri, showHidden)
                }
                _uiState.update { it.copy(isLoading = false, androidItems = items) }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = t.message ?: "Permission denied reading Android folder.")
                }
            }
        }
    }

    fun createAndroidEntry(name: String, isDirectory: Boolean) {
        val currentUriStr = _uiState.value.androidBreadcrumbs.lastOrNull()?.first ?: return
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            try {
                engine.createAndroidEntry(ctx, Uri.parse(currentUriStr), name, isDirectory)
                _uiState.update { it.copy(statusMessage = "Created $name in Android storage.") }
                refreshAndroid()
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Could not create Android entry.") }
            }
        }
    }

    fun renameAndroidEntry(uriString: String, newName: String) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            try {
                engine.renameAndroidEntry(ctx, Uri.parse(uriString), newName)
                _uiState.update { it.copy(statusMessage = "Renamed to $newName.") }
                refreshAndroid()
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Rename failed.") }
            }
        }
    }

    fun deleteAndroidEntry(uriString: String) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            try {
                engine.deleteAndroidEntry(ctx, Uri.parse(uriString))
                _uiState.update { it.copy(statusMessage = "Deleted from Android folder.") }
                refreshAndroid()
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Delete failed.") }
            }
        }
    }

    fun previewAndroidDoc(doc: AndroidDocItem) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            try {
                val preview = engine.previewAndroidDocument(ctx, Uri.parse(doc.uriString), doc.name, doc.sizeBytes)
                _uiState.update { it.copy(preview = preview, previewLinuxRelativePath = null) }
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Could not preview Android file.") }
            }
        }
    }

    /**
     * Explicit Android SAF -> Linux Project copy bridge.
     */
    fun bridgeAndroidItemToLinux(doc: AndroidDocItem) {
        val proj = _uiState.value.project
        if (proj == null) {
            _uiState.update { it.copy(errorMessage = "Select or create a Linux project first before copying from Android storage.") }
            return
        }
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val bytes = engine.copyAndroidToLinux(
                    context = ctx,
                    sourceDocUri = Uri.parse(doc.uriString),
                    sourceName = doc.name,
                    isDirectory = doc.isDirectory,
                    workspaceRoot = File(proj.hostRootPath),
                    destRelativeDir = _uiState.value.linuxRelativeDir,
                )
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = "Bridged \"${doc.name}\" (${bytes / 1024} KB) into ${proj.linuxGuestPath}/${_uiState.value.linuxRelativeDir}",
                    )
                }
                refreshLinux()
            } catch (t: Throwable) {
                _uiState.update { it.copy(isLoading = false, errorMessage = t.message ?: "Bridge copy failed.") }
            }
        }
    }

    /**
     * Explicit Linux Project -> Android SAF export bridge.
     */
    fun bridgeLinuxItemToAndroid(item: LinuxFileItem, targetAndroidUri: Uri? = null) {
        val proj = _uiState.value.project ?: return
        val destUri = targetAndroidUri
            ?: _uiState.value.androidBreadcrumbs.lastOrNull()?.first?.let { Uri.parse(it) }
            ?: _uiState.value.activeAndroidRoot?.uri?.let { Uri.parse(it) }
        if (destUri == null) {
            _uiState.update { it.copy(errorMessage = "Approve an Android folder first to export files from Linux.") }
            return
        }
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val bytes = engine.copyLinuxToAndroid(
                    context = ctx,
                    workspaceRoot = File(proj.hostRootPath),
                    sourceRelativePath = item.relativePath,
                    destAndroidFolderUri = destUri,
                )
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = "Exported \"${item.name}\" (${bytes / 1024} KB) to Android storage.",
                    )
                }
                refreshAndroid()
            } catch (t: Throwable) {
                _uiState.update { it.copy(isLoading = false, errorMessage = t.message ?: "Export bridge failed.") }
            }
        }
    }
}
