package com.infinitycode.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.ProviderRepository
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.editor.DiffResult
import com.infinitycode.editor.EditorExplorerEngine
import com.infinitycode.editor.EditorFileKind
import com.infinitycode.editor.EditorFontFamily
import com.infinitycode.editor.EditorProblem
import com.infinitycode.editor.EditorThemePreset
import com.infinitycode.editor.EditorWorkspaceStore
import com.infinitycode.editor.FuzzyFileMatch
import com.infinitycode.editor.LineDiffEngine
import com.infinitycode.editor.PersistedEditorPreferences
import com.infinitycode.editor.PersistedProjectEditorState
import com.infinitycode.editor.computeStaticProblems
import com.infinitycode.engine.GitStatusSnapshot
import com.infinitycode.engine.LinuxFileItem
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeStreamEvent
import com.infinitycode.engine.ProotRunner
import com.infinitycode.engine.WorkspacePathGuard
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.ExitSafetyRegistry
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class EditorAiAction(val label: String, val producesDiff: Boolean) {
    EXPLAIN("Explain", producesDiff = false),
    FIX("Fix", producesDiff = true),
    REFACTOR("Refactor", producesDiff = true),
    TESTS("Tests", producesDiff = true),
}

data class EditorTabState(
    val id: String,
    val projectId: String,
    val hostRootPath: String,
    val relativePath: String,
    val displayName: String,
    val extension: String,
    val content: String,
    val savedDiskContent: String,
    val diskSha256: String,
    val diskModifiedAtMs: Long,
    val totalFileBytes: Long,
    val isDirty: Boolean = false,
    val isLargeFileReadOnly: Boolean = false,
    val fileKind: EditorFileKind = EditorFileKind.TEXT,
    val imageFilePath: String? = null,
    val binaryNoticeMessage: String? = null,
    val lastApplyWasUndoableDiff: Boolean = false,
    val externalChangeDetected: Boolean = false,
    val externalDiskContent: String? = null,
    val contentVersion: Int = 1,
    val problems: List<EditorProblem> = emptyList(),
)

data class PendingEditorDiff(
    val tabId: String,
    val title: String,
    val subtitle: String,
    val originalContent: String,
    val proposedContent: String,
    val diff: DiffResult,
    val isExternalReloadDiff: Boolean = false,
)

data class PendingDirtyDeletePrompt(
    val relativePath: String,
    val displayName: String,
    val isDirectory: Boolean,
    val affectedDirtyTabIds: List<String>,
)

data class EditorOutputLine(
    val timestamp: String,
    val tag: String,
    val message: String,
    val isError: Boolean = false,
)

data class EditorExplorerUiState(
    val isLoadingRoot: Boolean = false,
    val rootError: String? = null,
    val childrenByDir: Map<String, List<LinuxFileItem>> = emptyMap(),
    val expandedDirs: Set<String> = emptySet(),
    val loadingDirs: Set<String> = emptySet(),
    val dirErrors: Map<String, String> = emptyMap(),
    val selectedFolderRelPath: String = "",
    val recentFiles: List<String> = emptyList(),
    val gitStatusByPath: Map<String, String> = emptyMap(),
    val goToFileQuery: String = "",
    val goToFileIncludeIgnored: Boolean = false,
    val isSearchingFiles: Boolean = false,
    val goToFileResults: List<FuzzyFileMatch> = emptyList(),
)

data class EditorUiState(
    val project: ProjectEntity? = null,
    val tabs: List<EditorTabState> = emptyList(),
    val activeTabId: String? = null,
    val themePreset: EditorThemePreset = EditorThemePreset.DARCULA,
    val fontFamily: EditorFontFamily = EditorFontFamily.JETBRAINS_MONO,
    val fontSizeSp: Float = 14f,
    val tabWidth: Int = 4,
    val wordWrap: Boolean = false,
    val showWhitespace: Boolean = false,
    val showLineNumbers: Boolean = true,
    val searchBarVisible: Boolean = false,
    val searchQuery: String = "",
    val replaceQuery: String = "",
    val searchCaseSensitive: Boolean = false,
    val searchWholeWord: Boolean = false,
    val searchRegex: Boolean = false,
    val searchRegexError: String? = null,
    val searchMatchCount: Int = 0,
    val searchCurrentIndex: Int = -1,
    val activeCursorLine: Int = 1,
    val activeCursorColumn: Int = 1,
    val explorer: EditorExplorerUiState = EditorExplorerUiState(),
    val pendingDirtyDeletePrompt: PendingDirtyDeletePrompt? = null,
    val isAiBusy: Boolean = false,
    val aiStatusText: String = "",
    val aiExplanationTitle: String? = null,
    val aiExplanationText: String? = null,
    val pendingDiff: PendingEditorDiff? = null,
    val outputLogs: List<EditorOutputLine> = emptyList(),
    val statusBanner: String? = null,
    val errorMessage: String? = null,
) {
    val activeTab: EditorTabState?
        get() = tabs.firstOrNull { it.id == activeTabId }

    val allProblems: List<EditorProblem>
        get() = tabs.flatMap { it.problems }
}

/**
 * Pure core buffer/file logic for [EditorViewModel] that can also be verified directly in fast JVM
 * unit tests (binary/image detection, external modification protection, large-file safety, diff apply/reject).
 */
object EditorBufferPolicy {
    const val LARGE_FILE_THRESHOLD_BYTES: Long = 1L * 1024L * 1024L // 1 MB
    const val LARGE_FILE_PREVIEW_BYTES: Int = 128 * 1024 // 128 KB

    fun sha256Of(text: String): String = sha256Bytes(text.toByteArray(Charsets.UTF_8))

    fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Bytes(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun readFileSafely(
        workspaceRoot: File,
        relativePath: String,
        forceLoadLarge: Boolean = false,
    ): LoadedFileSnapshot {
        val target = WorkspacePathGuard.resolveInside(workspaceRoot, relativePath)
        if (!target.exists() || target.isDirectory) {
            throw IllegalArgumentException("File does not exist inside project: $relativePath")
        }
        val size = target.length()
        val mtime = target.lastModified()
        val canonicalRel = WorkspacePathGuard.relativePathFromRoot(workspaceRoot, target)
        val ext = target.extension.lowercase()
        val kind = EditorExplorerEngine.classifyFile(workspaceRoot, canonicalRel)

        if (kind == EditorFileKind.IMAGE) {
            return LoadedFileSnapshot(
                relativePath = canonicalRel,
                displayName = target.name,
                extension = ext,
                content = "",
                diskSha256 = sha256File(target),
                modifiedAtMs = mtime,
                totalBytes = size,
                isLargeReadOnly = true,
                fileKind = EditorFileKind.IMAGE,
                imageFilePath = target.absolutePath,
            )
        }

        if (kind == EditorFileKind.BINARY) {
            val kbLabel = String.format(Locale.US, "%.1f KB", size / 1024.0)
            return LoadedFileSnapshot(
                relativePath = canonicalRel,
                displayName = target.name,
                extension = ext,
                content = "",
                diskSha256 = sha256File(target),
                modifiedAtMs = mtime,
                totalBytes = size,
                isLargeReadOnly = true,
                fileKind = EditorFileKind.BINARY,
                binaryNoticeMessage = "\"${target.name}\" is a binary file ($kbLabel) and cannot be edited as text.",
            )
        }

        if (size > LARGE_FILE_THRESHOLD_BYTES && !forceLoadLarge) {
            val previewBytes = FileInputStream(target).use { input ->
                val buf = ByteArray(LARGE_FILE_PREVIEW_BYTES)
                val read = input.read(buf)
                if (read > 0) buf.copyOf(read) else ByteArray(0)
            }
            val text = String(previewBytes, Charsets.UTF_8)
            return LoadedFileSnapshot(
                relativePath = canonicalRel,
                displayName = target.name,
                extension = ext,
                content = text,
                diskSha256 = sha256File(target),
                modifiedAtMs = mtime,
                totalBytes = size,
                isLargeReadOnly = true,
                fileKind = EditorFileKind.TEXT,
            )
        }

        val fullText = target.readText(Charsets.UTF_8)
        return LoadedFileSnapshot(
            relativePath = canonicalRel,
            displayName = target.name,
            extension = ext,
            content = fullText,
            diskSha256 = sha256Of(fullText),
            modifiedAtMs = mtime,
            totalBytes = size,
            isLargeReadOnly = false,
            fileKind = EditorFileKind.TEXT,
        )
    }

    /**
     * Reconciles a tab with the current file on disk:
     * - If disk hash matches `tab.diskSha256`: no change.
     * - If disk changed AND tab is clean (`!isDirty`): safely reloads disk content.
     * - If disk changed AND tab has unsaved edits (`isDirty`): NEVER overwrites user edits;
     *   marks `externalChangeDetected = true` and attaches `externalDiskContent`.
     */
    fun reconcileExternalDiskChange(tab: EditorTabState): ExternalReconcileResult {
        if (tab.fileKind != EditorFileKind.TEXT || tab.isLargeFileReadOnly) {
            return ExternalReconcileResult.Unchanged(tab)
        }
        val root = File(tab.hostRootPath)
        val target = runCatching { WorkspacePathGuard.resolveInside(root, tab.relativePath) }.getOrNull()
            ?: return ExternalReconcileResult.Unchanged(tab)
        if (!target.exists() || target.isDirectory) return ExternalReconcileResult.Unchanged(tab)

        val currentSha = runCatching { sha256File(target) }.getOrNull()
            ?: return ExternalReconcileResult.Unchanged(tab)
        if (currentSha == tab.diskSha256) {
            return ExternalReconcileResult.Unchanged(tab)
        }

        val diskText = if (target.length() <= LARGE_FILE_THRESHOLD_BYTES) {
            target.readText(Charsets.UTF_8)
        } else {
            return ExternalReconcileResult.ConflictProtected(
                tab.copy(externalChangeDetected = true, externalDiskContent = null)
            )
        }

        return if (!tab.isDirty) {
            val reloaded = tab.copy(
                content = diskText,
                savedDiskContent = diskText,
                diskSha256 = currentSha,
                diskModifiedAtMs = target.lastModified(),
                totalFileBytes = target.length(),
                lastApplyWasUndoableDiff = false,
                externalChangeDetected = false,
                externalDiskContent = null,
                contentVersion = tab.contentVersion + 1,
                problems = computeStaticProblems(tab.relativePath, diskText),
            )
            ExternalReconcileResult.ReloadedCleanly(reloaded)
        } else {
            val protectedTab = tab.copy(
                externalChangeDetected = true,
                externalDiskContent = diskText,
            )
            ExternalReconcileResult.ConflictProtected(protectedTab)
        }
    }

    /**
     * Writes tab content to disk inside workspace confinement. Refuses to silently overwrite if
     * disk changed externally while the buffer was dirty unless [forceOverwriteExternal] is true.
     */
    fun saveTabToDisk(
        tab: EditorTabState,
        forceOverwriteExternal: Boolean = false,
    ): SaveTabResult {
        if (tab.fileKind != EditorFileKind.TEXT) {
            return SaveTabResult.BlockedReadOnly("Cannot save a non-text file in the text editor.")
        }
        if (tab.isLargeFileReadOnly) {
            return SaveTabResult.BlockedReadOnly("Large file is open in read-only preview mode. Load the full file before saving.")
        }
        val root = File(tab.hostRootPath)
        val target = WorkspacePathGuard.resolveInside(root, tab.relativePath)
        if (target.exists() && !forceOverwriteExternal) {
            val currentDiskSha = sha256File(target)
            if (currentDiskSha != tab.diskSha256) {
                val diskText = if (target.length() <= LARGE_FILE_THRESHOLD_BYTES) {
                    target.readText(Charsets.UTF_8)
                } else null
                return SaveTabResult.ExternalConflict(
                    updatedTab = tab.copy(externalChangeDetected = true, externalDiskContent = diskText),
                    message = "${tab.displayName} was modified on disk (for example by OpenCode). Review diff or choose Keep Mine / Reload.",
                )
            }
        }
        val bytes = tab.content.toByteArray(Charsets.UTF_8)
        WorkspacePathGuard.ensureFreeSpace(target.parentFile ?: root, bytes.size.toLong())
        target.writeBytes(bytes)
        val newSha = sha256Of(tab.content)
        val savedTab = tab.copy(
            savedDiskContent = tab.content,
            diskSha256 = newSha,
            diskModifiedAtMs = target.lastModified(),
            totalFileBytes = target.length(),
            isDirty = false,
            lastApplyWasUndoableDiff = false,
            externalChangeDetected = false,
            externalDiskContent = null,
            problems = computeStaticProblems(tab.relativePath, tab.content),
        )
        return SaveTabResult.Saved(savedTab)
    }
}

data class LoadedFileSnapshot(
    val relativePath: String,
    val displayName: String,
    val extension: String,
    val content: String,
    val diskSha256: String,
    val modifiedAtMs: Long,
    val totalBytes: Long,
    val isLargeReadOnly: Boolean,
    val fileKind: EditorFileKind = EditorFileKind.TEXT,
    val imageFilePath: String? = null,
    val binaryNoticeMessage: String? = null,
)

sealed class ExternalReconcileResult {
    data class Unchanged(val tab: EditorTabState) : ExternalReconcileResult()
    data class ReloadedCleanly(val tab: EditorTabState) : ExternalReconcileResult()
    data class ConflictProtected(val tab: EditorTabState) : ExternalReconcileResult()
}

sealed class SaveTabResult {
    data class Saved(val tab: EditorTabState) : SaveTabResult()
    data class ExternalConflict(val updatedTab: EditorTabState, val message: String) : SaveTabResult()
    data class BlockedReadOnly(val message: String) : SaveTabResult()
}

class EditorViewModel(application: Application) : AndroidViewModel(application) {

    private val db = InfinityDatabase.getInstance(application)
    private val providerRepo = ProviderRepository(db.providerDao())
    private val prefsRepo = InstallPreferencesRepository(application)
    private val workspaceStore = EditorWorkspaceStore(application)
    private val explorerEngine = EditorExplorerEngine()
    private val prootRunner = ProotRunner(application)
    private val openCodeClient = OpenCodeClient()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private var activeAiJob: Job? = null
    private var problemsScanJob: Job? = null
    private var fuzzySearchJob: Job? = null
    private var explorerLoadJob: Job? = null

    init {
        viewModelScope.launch {
            val savedPrefs = runCatching { workspaceStore.loadPreferences() }.getOrNull()
            if (savedPrefs != null) {
                _uiState.update { state ->
                    state.copy(
                        themePreset = savedPrefs.themePreset,
                        fontFamily = savedPrefs.fontFamily,
                        fontSizeSp = savedPrefs.fontSizeSp,
                        tabWidth = savedPrefs.tabWidth,
                        wordWrap = savedPrefs.wordWrap,
                        showWhitespace = savedPrefs.showWhitespace,
                        showLineNumbers = savedPrefs.showLineNumbers,
                    )
                }
            }
            var lastObservedSettingsSize: Int? = null
            prefsRepo.stateFlow
                .filter { it.isLoaded }
                .map { it.editorFontSizeSp }
                .distinctUntilChanged()
                .collect { settingsSizeSp ->
                    val target = settingsSizeSp.toFloat().coerceIn(10f, 28f)
                    val isInitialEmission = lastObservedSettingsSize == null
                    lastObservedSettingsSize = settingsSizeSp
                    // On first load, prefer persisted Settings font size if it differs from the default 14sp
                    // or whenever the user actively changes the Settings slider afterward.
                    if (!isInitialEmission || settingsSizeSp != 14) {
                        if (kotlin.math.abs(_uiState.value.fontSizeSp - target) >= 0.5f) {
                            _uiState.update { it.copy(fontSizeSp = target) }
                            persistPreferencesAsync(syncSettingsFontSize = false)
                        }
                    }
                }
        }
        // Notification "Exit app" must warn instead of silently dropping unsaved buffers.
        viewModelScope.launch {
            _uiState
                .map { state -> state.tabs.count { it.isDirty } }
                .distinctUntilChanged()
                .collect(ExitSafetyRegistry::setUnsavedEditorTabs)
        }
    }

    override fun onCleared() {
        ExitSafetyRegistry.setUnsavedEditorTabs(0)
        super.onCleared()
    }

    fun bindProject(project: ProjectEntity?) {
        val previous = _uiState.value.project
        if (previous?.id == project?.id) {
            checkExternalDiskChanges()
            refreshExplorerRoot()
            return
        }
        _uiState.update { state ->
            state.copy(
                project = project,
                tabs = if (project == null) emptyList() else state.tabs.filter { it.projectId == project.id },
                activeTabId = if (project == null) null else state.tabs.firstOrNull { it.projectId == project.id }?.id,
                explorer = EditorExplorerUiState(),
                pendingDirtyDeletePrompt = null,
            )
        }
        if (project != null) {
            appendOutput("IDE", "Workspace root: ${project.linuxGuestPath} (TextMate syntax + local static checks; no LSP)")
            restoreProjectWorkspace(project)
        }
    }

    private fun restoreProjectWorkspace(project: ProjectEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = runCatching { workspaceStore.loadProjectState(project.id) }
                .getOrDefault(PersistedProjectEditorState())
            _uiState.update { state ->
                state.copy(
                    explorer = state.explorer.copy(
                        expandedDirs = saved.expandedDirs,
                        recentFiles = saved.recentFiles,
                    )
                )
            }
            loadExplorerDirectories(project, saved.expandedDirs)

            val root = File(project.hostRootPath)
            val restoredTabs = ArrayList<EditorTabState>()
            for (rel in saved.openTabPaths) {
                val target = runCatching { WorkspacePathGuard.resolveInside(root, rel) }.getOrNull()
                if (target != null && target.isFile) {
                    runCatching { buildTabFromDisk(project, rel, forceLoadLarge = false) }
                        .getOrNull()
                        ?.let { restoredTabs.add(it) }
                }
            }
            if (restoredTabs.isNotEmpty()) {
                val active = restoredTabs.firstOrNull { it.relativePath == saved.activeTabPath } ?: restoredTabs.first()
                _uiState.update { state ->
                    val existingPaths = state.tabs.map { it.relativePath }.toSet()
                    val merged = state.tabs + restoredTabs.filter { it.relativePath !in existingPaths }
                    state.copy(
                        tabs = merged,
                        activeTabId = state.activeTabId ?: active.id,
                    )
                }
            }
        }
    }

    fun refreshExplorerRoot() {
        val project = _uiState.value.project ?: return
        explorerLoadJob?.cancel()
        explorerLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val expanded = _uiState.value.explorer.expandedDirs
            loadExplorerDirectories(project, expanded)
        }
    }

    private suspend fun loadExplorerDirectories(
        project: ProjectEntity,
        expandedDirs: Set<String>,
    ) {
        _uiState.update {
            it.copy(explorer = it.explorer.copy(isLoadingRoot = true, rootError = null))
        }
        val rootDir = File(project.hostRootPath)
        try {
            val rootChildren = explorerEngine.listFolderChildren(rootDir, "", showHidden = true)
            val childrenMap = LinkedHashMap<String, List<LinuxFileItem>>()
            childrenMap[""] = rootChildren
            val dirErrors = LinkedHashMap<String, String>()
            val validExpanded = LinkedHashSet<String>()

            for (dirRel in expandedDirs) {
                runCatching {
                    val dirFile = WorkspacePathGuard.resolveInside(rootDir, dirRel)
                    if (dirFile.isDirectory) {
                        childrenMap[dirRel] = explorerEngine.listFolderChildren(rootDir, dirRel, showHidden = true)
                        validExpanded.add(dirRel)
                    }
                }.onFailure { err ->
                    dirErrors[dirRel] = err.message ?: "Unable to read folder"
                }
            }
            _uiState.update { state ->
                state.copy(
                    explorer = state.explorer.copy(
                        isLoadingRoot = false,
                        rootError = null,
                        childrenByDir = childrenMap,
                        expandedDirs = validExpanded,
                        dirErrors = dirErrors,
                    )
                )
            }
        } catch (t: Throwable) {
            _uiState.update { state ->
                state.copy(
                    explorer = state.explorer.copy(
                        isLoadingRoot = false,
                        rootError = t.message ?: "Unable to read project directory.",
                    )
                )
            }
        }
    }

    fun toggleExplorerFolder(relativeDir: String) {
        val project = _uiState.value.project ?: return
        val currentExpanded = _uiState.value.explorer.expandedDirs
        if (relativeDir in currentExpanded) {
            val next = currentExpanded - relativeDir
            _uiState.update {
                it.copy(
                    explorer = it.explorer.copy(
                        expandedDirs = next,
                        selectedFolderRelPath = relativeDir,
                    )
                )
            }
            persistProjectStateAsync()
            return
        }

        val next = currentExpanded + relativeDir
        _uiState.update {
            it.copy(
                explorer = it.explorer.copy(
                    expandedDirs = next,
                    loadingDirs = it.explorer.loadingDirs + relativeDir,
                    dirErrors = it.explorer.dirErrors - relativeDir,
                    selectedFolderRelPath = relativeDir,
                )
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val rootDir = File(project.hostRootPath)
            runCatching {
                explorerEngine.listFolderChildren(rootDir, relativeDir, showHidden = true)
            }.onSuccess { items ->
                _uiState.update { state ->
                    state.copy(
                        explorer = state.explorer.copy(
                            childrenByDir = state.explorer.childrenByDir + (relativeDir to items),
                            loadingDirs = state.explorer.loadingDirs - relativeDir,
                        )
                    )
                }
                persistProjectStateAsync()
            }.onFailure { err ->
                _uiState.update { state ->
                    state.copy(
                        explorer = state.explorer.copy(
                            loadingDirs = state.explorer.loadingDirs - relativeDir,
                            dirErrors = state.explorer.dirErrors + (relativeDir to (err.message ?: "Permission denied")),
                        )
                    )
                }
            }
        }
    }

    fun selectExplorerFolder(relativeDir: String) {
        _uiState.update { it.copy(explorer = it.explorer.copy(selectedFolderRelPath = relativeDir)) }
    }

    fun setGoToFileQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                explorer = state.explorer.copy(
                    goToFileQuery = query,
                    isSearchingFiles = query.isNotBlank(),
                    goToFileResults = if (query.isBlank()) emptyList() else state.explorer.goToFileResults,
                )
            )
        }
        if (query.isBlank()) {
            fuzzySearchJob?.cancel()
            return
        }
        triggerFuzzySearch()
    }

    fun toggleGoToFileIncludeIgnored() {
        _uiState.update { state ->
            state.copy(
                explorer = state.explorer.copy(
                    goToFileIncludeIgnored = !state.explorer.goToFileIncludeIgnored
                )
            )
        }
        if (_uiState.value.explorer.goToFileQuery.isNotBlank()) {
            triggerFuzzySearch()
        }
    }

    private fun triggerFuzzySearch() {
        val project = _uiState.value.project ?: return
        val query = _uiState.value.explorer.goToFileQuery
        val includeIgnored = _uiState.value.explorer.goToFileIncludeIgnored
        fuzzySearchJob?.cancel()
        fuzzySearchJob = viewModelScope.launch(Dispatchers.IO) {
            delay(90L)
            val results = explorerEngine.searchProjectFilesFuzzy(
                workspaceRoot = File(project.hostRootPath),
                query = query,
                includeIgnored = includeIgnored,
            )
            _uiState.update { state ->
                if (state.explorer.goToFileQuery == query && state.explorer.goToFileIncludeIgnored == includeIgnored) {
                    state.copy(
                        explorer = state.explorer.copy(
                            isSearchingFiles = false,
                            goToFileResults = results,
                        )
                    )
                } else {
                    state
                }
            }
        }
    }

    fun updateGitStatuses(snapshot: GitStatusSnapshot) {
        val map = LinkedHashMap<String, String>()
        if (snapshot.isGitRepo) {
            for (change in snapshot.files) {
                val badge = when {
                    change.isConflicted -> "!"
                    change.isUntracked -> "U"
                    change.indexStatus == 'A' -> "A"
                    change.indexStatus == 'D' || change.workTreeStatus == 'D' -> "D"
                    else -> "M"
                }
                map[change.path] = badge
            }
        }
        _uiState.update { state ->
            state.copy(explorer = state.explorer.copy(gitStatusByPath = map))
        }
    }

    fun openFile(
        project: ProjectEntity,
        relativePath: String,
        forceLoadLarge: Boolean = false,
    ) {
        if (_uiState.value.project?.id != project.id) {
            bindProject(project)
        }
        val existing = _uiState.value.tabs.firstOrNull {
            it.projectId == project.id && it.relativePath == relativePath && (!forceLoadLarge || !it.isLargeFileReadOnly)
        }
        if (existing != null) {
            recordRecentFile(existing.relativePath)
            _uiState.update { it.copy(activeTabId = existing.id, errorMessage = null) }
            checkExternalDiskChanges()
            persistProjectStateAsync()
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val tab = buildTabFromDisk(project, relativePath, forceLoadLarge)
                recordRecentFile(tab.relativePath)
                _uiState.update { state ->
                    val replaced = state.tabs.filterNot {
                        it.projectId == project.id && it.relativePath == tab.relativePath
                    } + tab
                    state.copy(
                        tabs = replaced,
                        activeTabId = tab.id,
                        errorMessage = null,
                        statusBanner = if (tab.fileKind == EditorFileKind.TEXT && tab.isLargeFileReadOnly) {
                            "Opened ${tab.displayName} (${tab.totalFileBytes / 1024} KB) in bounded read-only preview mode."
                        } else {
                            null
                        },
                    )
                }
                persistProjectStateAsync()
                appendOutput(
                    "FILE",
                    "Opened ${tab.relativePath} (${tab.totalFileBytes} bytes${if (tab.isLargeFileReadOnly) ", read-only" else ""})",
                )
            } catch (t: Throwable) {
                val msg = t.message ?: "Unable to open $relativePath"
                _uiState.update { it.copy(errorMessage = msg) }
                appendOutput("FILE", msg, isError = true)
            }
        }
    }

    private fun buildTabFromDisk(
        project: ProjectEntity,
        relativePath: String,
        forceLoadLarge: Boolean,
    ): EditorTabState {
        val snap = EditorBufferPolicy.readFileSafely(
            workspaceRoot = File(project.hostRootPath),
            relativePath = relativePath,
            forceLoadLarge = forceLoadLarge,
        )
        return EditorTabState(
            id = UUID.randomUUID().toString(),
            projectId = project.id,
            hostRootPath = project.hostRootPath,
            relativePath = snap.relativePath,
            displayName = snap.displayName,
            extension = snap.extension,
            content = snap.content,
            savedDiskContent = snap.content,
            diskSha256 = snap.diskSha256,
            diskModifiedAtMs = snap.modifiedAtMs,
            totalFileBytes = snap.totalBytes,
            isDirty = false,
            isLargeFileReadOnly = snap.isLargeReadOnly,
            fileKind = snap.fileKind,
            imageFilePath = snap.imageFilePath,
            binaryNoticeMessage = snap.binaryNoticeMessage,
            problems = if (snap.fileKind == EditorFileKind.TEXT && !snap.isLargeReadOnly) {
                computeStaticProblems(snap.relativePath, snap.content)
            } else {
                emptyList()
            },
        )
    }

    private fun recordRecentFile(relativePath: String) {
        _uiState.update { state ->
            val next = (listOf(relativePath) + state.explorer.recentFiles.filterNot { it == relativePath })
                .take(EditorWorkspaceStore.MAX_RECENT_FILES)
            state.copy(explorer = state.explorer.copy(recentFiles = next))
        }
    }

    fun selectTab(tabId: String) {
        _uiState.update { it.copy(activeTabId = tabId, errorMessage = null) }
        _uiState.value.tabs.firstOrNull { it.id == tabId }?.let { recordRecentFile(it.relativePath) }
        checkExternalDiskChanges()
        persistProjectStateAsync()
    }

    fun closeTab(tabId: String) {
        _uiState.update { state ->
            val remaining = state.tabs.filterNot { it.id == tabId }
            val nextActive = if (state.activeTabId == tabId) remaining.lastOrNull()?.id else state.activeTabId
            state.copy(tabs = remaining, activeTabId = nextActive)
        }
        persistProjectStateAsync()
    }

    fun onContentEdited(tabId: String, newContent: String) {
        var editedPath: String? = null
        _uiState.update { state ->
            val updatedTabs = state.tabs.map { tab ->
                if (tab.id != tabId || tab.isLargeFileReadOnly || tab.fileKind != EditorFileKind.TEXT) {
                    tab
                } else {
                    editedPath = tab.relativePath
                    val dirty = newContent != tab.savedDiskContent
                    tab.copy(
                        content = newContent,
                        isDirty = dirty,
                        lastApplyWasUndoableDiff = false,
                    )
                }
            }
            state.copy(tabs = updatedTabs)
        }
        val relPath = editedPath ?: return
        problemsScanJob?.cancel()
        problemsScanJob = viewModelScope.launch(Dispatchers.Default) {
            delay(350L)
            val scanned = computeStaticProblems(relPath, newContent)
            _uiState.update { state ->
                val refreshed = state.tabs.map { tab ->
                    if (tab.id == tabId && tab.content == newContent) {
                        tab.copy(problems = scanned)
                    } else {
                        tab
                    }
                }
                state.copy(tabs = refreshed)
            }
        }
    }

    fun saveActiveTab(forceOverwriteExternal: Boolean = false) {
        val activeId = _uiState.value.activeTabId ?: return
        saveTab(activeId, forceOverwriteExternal)
    }

    fun saveTab(tabId: String, forceOverwriteExternal: Boolean = false) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                when (val result = EditorBufferPolicy.saveTabToDisk(tab, forceOverwriteExternal)) {
                    is SaveTabResult.Saved -> {
                        _uiState.update { state ->
                            val updatedTabs = state.tabs.map { current ->
                                if (current.id != tabId) {
                                    current
                                } else {
                                    val editedDuringSave = current.content != tab.content
                                    result.tab.copy(
                                        content = if (editedDuringSave) current.content else result.tab.content,
                                        isDirty = if (editedDuringSave) current.content != result.tab.savedDiskContent else false,
                                        contentVersion = if (editedDuringSave) current.contentVersion else result.tab.contentVersion,
                                        problems = if (editedDuringSave) current.problems else result.tab.problems,
                                    )
                                }
                            }
                            state.copy(
                                tabs = updatedTabs,
                                statusBanner = "Saved ${result.tab.displayName}",
                                errorMessage = null,
                            )
                        }
                        appendOutput("SAVE", "Saved ${result.tab.relativePath} (${result.tab.totalFileBytes} bytes)")
                        refreshExplorerRoot()
                    }
                    is SaveTabResult.ExternalConflict -> {
                        _uiState.update { state ->
                            val updatedTabs = state.tabs.map { current ->
                                if (current.id != tabId) {
                                    current
                                } else {
                                    current.copy(
                                        externalChangeDetected = result.updatedTab.externalChangeDetected,
                                        externalDiskContent = result.updatedTab.externalDiskContent,
                                    )
                                }
                            }
                            state.copy(tabs = updatedTabs, errorMessage = result.message)
                        }
                        appendOutput("CONFLICT", result.message, isError = true)
                    }
                    is SaveTabResult.BlockedReadOnly -> {
                        _uiState.update { it.copy(errorMessage = result.message) }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                val msg = t.message ?: "Failed to save ${tab.displayName}"
                _uiState.update { it.copy(errorMessage = msg) }
                appendOutput("SAVE", msg, isError = true)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Project Explorer Operations (Create / Rename / Duplicate / Delete / SAF)
    // -------------------------------------------------------------------------

    fun createNewFile(parentRelativeDir: String, name: String, useTemplate: Boolean) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val root = File(project.hostRootPath)
                val created = explorerEngine.createFileWithOptionalTemplate(
                    workspaceRoot = root,
                    parentRelativeDir = parentRelativeDir,
                    name = name,
                    useTemplate = useTemplate,
                )
                val rel = WorkspacePathGuard.relativePathFromRoot(root, created)
                val expanded = if (parentRelativeDir.isNotBlank()) {
                    _uiState.value.explorer.expandedDirs + parentRelativeDir
                } else {
                    _uiState.value.explorer.expandedDirs
                }
                _uiState.update {
                    it.copy(
                        explorer = it.explorer.copy(expandedDirs = expanded),
                        statusBanner = "Created $rel",
                        errorMessage = null,
                    )
                }
                loadExplorerDirectories(project, expanded)
                openFile(project, rel)
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Unable to create file.") }
            }
        }
    }

    fun createNewFolder(parentRelativeDir: String, name: String) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val root = File(project.hostRootPath)
                val created = explorerEngine.createFolder(root, parentRelativeDir, name)
                val rel = WorkspacePathGuard.relativePathFromRoot(root, created)
                val expanded = _uiState.value.explorer.expandedDirs +
                    listOfNotNull(parentRelativeDir.takeIf { it.isNotBlank() }, rel)
                _uiState.update {
                    it.copy(
                        explorer = it.explorer.copy(expandedDirs = expanded, selectedFolderRelPath = rel),
                        statusBanner = "Created folder $rel",
                        errorMessage = null,
                    )
                }
                loadExplorerDirectories(project, expanded)
                persistProjectStateAsync()
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Unable to create folder.") }
            }
        }
    }

    fun renameEntry(relativePath: String, newName: String) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val root = File(project.hostRootPath)
                val renamed = explorerEngine.renameEntry(root, relativePath, newName)
                val newRel = WorkspacePathGuard.relativePathFromRoot(root, renamed)
                val prefix = "$relativePath/"
                _uiState.update { state ->
                    val updatedTabs = state.tabs.map { tab ->
                        when {
                            tab.relativePath == relativePath -> tab.copy(
                                relativePath = newRel,
                                displayName = renamed.name,
                                extension = renamed.extension.lowercase(),
                                imageFilePath = if (tab.fileKind == EditorFileKind.IMAGE) renamed.absolutePath else tab.imageFilePath,
                            )
                            tab.relativePath.startsWith(prefix) -> {
                                val updatedRel = "$newRel/${tab.relativePath.removePrefix(prefix)}"
                                tab.copy(relativePath = updatedRel)
                            }
                            else -> tab
                        }
                    }
                    val updatedRecent = state.explorer.recentFiles.map { path ->
                        when {
                            path == relativePath -> newRel
                            path.startsWith(prefix) -> "$newRel/${path.removePrefix(prefix)}"
                            else -> path
                        }
                    }
                    state.copy(
                        tabs = updatedTabs,
                        explorer = state.explorer.copy(recentFiles = updatedRecent),
                        statusBanner = "Renamed to ${renamed.name}",
                        errorMessage = null,
                    )
                }
                refreshExplorerRoot()
                persistProjectStateAsync()
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Rename failed.") }
            }
        }
    }

    fun duplicateEntry(relativePath: String) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val root = File(project.hostRootPath)
                val duplicated = explorerEngine.duplicateEntry(root, relativePath)
                val rel = WorkspacePathGuard.relativePathFromRoot(root, duplicated)
                _uiState.update { it.copy(statusBanner = "Duplicated as $rel", errorMessage = null) }
                refreshExplorerRoot()
                if (duplicated.isFile) {
                    openFile(project, rel)
                }
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Duplicate failed.") }
            }
        }
    }

    fun requestDeleteEntry(item: LinuxFileItem) {
        val prefix = "${item.relativePath}/"
        val dirtyAffected = _uiState.value.tabs.filter { tab ->
            tab.isDirty && (tab.relativePath == item.relativePath || tab.relativePath.startsWith(prefix))
        }
        if (dirtyAffected.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    pendingDirtyDeletePrompt = PendingDirtyDeletePrompt(
                        relativePath = item.relativePath,
                        displayName = item.name,
                        isDirectory = item.isDirectory,
                        affectedDirtyTabIds = dirtyAffected.map { t -> t.id },
                    )
                )
            }
            return
        }
        performDeleteEntry(item.relativePath)
    }

    fun confirmForceDirtyDelete() {
        val prompt = _uiState.value.pendingDirtyDeletePrompt ?: return
        _uiState.update { it.copy(pendingDirtyDeletePrompt = null) }
        performDeleteEntry(prompt.relativePath)
    }

    fun dismissDirtyDeletePrompt() {
        _uiState.update { it.copy(pendingDirtyDeletePrompt = null) }
    }

    private fun performDeleteEntry(relativePath: String) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val root = File(project.hostRootPath)
                explorerEngine.deleteEntry(root, relativePath)
                val prefix = "$relativePath/"
                _uiState.update { state ->
                    val remainingTabs = state.tabs.filterNot {
                        it.relativePath == relativePath || it.relativePath.startsWith(prefix)
                    }
                    val nextActive = if (state.activeTabId != null && remainingTabs.none { it.id == state.activeTabId }) {
                        remainingTabs.lastOrNull()?.id
                    } else {
                        state.activeTabId
                    }
                    val remainingRecent = state.explorer.recentFiles.filterNot {
                        it == relativePath || it.startsWith(prefix)
                    }
                    state.copy(
                        tabs = remainingTabs,
                        activeTabId = nextActive,
                        explorer = state.explorer.copy(recentFiles = remainingRecent),
                        statusBanner = "Deleted $relativePath",
                        errorMessage = null,
                    )
                }
                refreshExplorerRoot()
                persistProjectStateAsync()
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Delete failed.") }
            }
        }
    }

    fun importAndroidFileUri(uri: Uri) {
        importAndroidSafUri(uri, isDirectory = false)
    }

    fun importAndroidFolderUri(uri: Uri) {
        importAndroidSafUri(uri, isDirectory = true)
    }

    private fun importAndroidSafUri(uri: Uri, isDirectory: Boolean) {
        val project = _uiState.value.project ?: return
        val destRelDir = _uiState.value.explorer.selectedFolderRelPath
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (destRel, bytes) = explorerEngine.importFromAndroidSaf(
                    context = getApplication(),
                    uri = uri,
                    isDirectory = isDirectory,
                    workspaceRoot = File(project.hostRootPath),
                    destRelativeDir = destRelDir,
                )
                _uiState.update {
                    it.copy(
                        statusBanner = "Imported $destRel (${bytes / 1024} KB)",
                        errorMessage = null,
                    )
                }
                refreshExplorerRoot()
                if (!isDirectory) {
                    openFile(project, destRel)
                }
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Import failed.") }
            }
        }
    }

    // -------------------------------------------------------------------------
    // External Disk Reconciliation & AI Diff Review
    // -------------------------------------------------------------------------

    fun checkExternalDiskChanges() {
        val snapshotProjectId = _uiState.value.project?.id
        val currentTabs = _uiState.value.tabs
        if (currentTabs.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val reloadedNames = mutableListOf<String>()
            val conflictNames = mutableListOf<String>()
            val resultsById = HashMap<String, ExternalReconcileResult>(currentTabs.size)
            for (tab in currentTabs) {
                resultsById[tab.id] = EditorBufferPolicy.reconcileExternalDiskChange(tab)
            }
            _uiState.update { state ->
                if (state.project?.id != snapshotProjectId) return@update state
                val mergedTabs = state.tabs.map { live ->
                    val res = resultsById[live.id] ?: return@map live
                    when (res) {
                        is ExternalReconcileResult.Unchanged -> live
                        is ExternalReconcileResult.ReloadedCleanly -> {
                            val editedMeanwhile = live.isDirty || live.content != currentTabs.firstOrNull { it.id == live.id }?.content
                            if (editedMeanwhile) {
                                conflictNames.add(live.displayName)
                                live.copy(
                                    externalChangeDetected = true,
                                    externalDiskContent = res.tab.content,
                                )
                            } else {
                                reloadedNames.add(live.displayName)
                                res.tab
                            }
                        }
                        is ExternalReconcileResult.ConflictProtected -> {
                            conflictNames.add(live.displayName)
                            live.copy(
                                externalChangeDetected = true,
                                externalDiskContent = res.tab.externalDiskContent,
                            )
                        }
                    }
                }
                state.copy(
                    tabs = mergedTabs,
                    statusBanner = when {
                        conflictNames.isNotEmpty() ->
                            "External edit detected on ${conflictNames.joinToString()} — unsaved edits preserved."
                        reloadedNames.isNotEmpty() ->
                            "Reloaded external edits to ${reloadedNames.joinToString()}"
                        else -> state.statusBanner
                    },
                )
            }
            reloadedNames.forEach { appendOutput("SYNC", "Reloaded $it from disk (agent/external change).") }
            conflictNames.forEach {
                appendOutput("CONFLICT", "Protected unsaved buffer in $it after external disk modification.", isError = true)
            }
        }
    }

    fun inspectExternalConflictDiff(tabId: String) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val diskText = tab.externalDiskContent ?: return
        val diff = LineDiffEngine.computeLineDiff(tab.content, diskText)
        _uiState.update {
            it.copy(
                pendingDiff = PendingEditorDiff(
                    tabId = tab.id,
                    title = "Disk changes for ${tab.displayName}",
                    subtitle = "Red = your unsaved edits · Green = version on disk",
                    originalContent = tab.content,
                    proposedContent = diskText,
                    diff = diff,
                    isExternalReloadDiff = true,
                )
            )
        }
    }

    fun reloadTabFromDisk(tabId: String) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val project = _uiState.value.project ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val snap = EditorBufferPolicy.readFileSafely(File(project.hostRootPath), tab.relativePath, forceLoadLarge = true)
                _uiState.update { state ->
                    if (state.project?.id != project.id) return@update state
                    val updatedTabs = state.tabs.map { live ->
                        if (live.id != tabId) live else live.copy(
                            content = snap.content,
                            savedDiskContent = snap.content,
                            diskSha256 = snap.diskSha256,
                            diskModifiedAtMs = snap.modifiedAtMs,
                            totalFileBytes = snap.totalBytes,
                            isDirty = false,
                            isLargeFileReadOnly = false,
                            lastApplyWasUndoableDiff = false,
                            externalChangeDetected = false,
                            externalDiskContent = null,
                            contentVersion = live.contentVersion + 1,
                            problems = computeStaticProblems(live.relativePath, snap.content),
                        )
                    }
                    state.copy(
                        tabs = updatedTabs,
                        pendingDiff = null,
                        statusBanner = "Reloaded ${tab.displayName} from disk.",
                    )
                }
                appendOutput("SYNC", "Reloaded ${tab.relativePath} from disk.")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Reload failed.") }
            }
        }
    }

    fun keepLocalEditsOverExternal(tabId: String) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        replaceTab(tab.copy(externalChangeDetected = false, externalDiskContent = null))
        saveTab(tabId, forceOverwriteExternal = true)
    }

    fun runAiAction(action: EditorAiAction) {
        val tab = _uiState.value.activeTab ?: return
        val project = _uiState.value.project
        if (tab.fileKind != EditorFileKind.TEXT) {
            _uiState.update { it.copy(errorMessage = "AI code actions only apply to text files.") }
            return
        }
        if (tab.isLargeFileReadOnly && action.producesDiff) {
            _uiState.update { it.copy(errorMessage = "Load the full file first before applying AI edits.") }
            return
        }

        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) {
            val msg = "OpenCode server is stopped. Start OpenCode before running AI ${action.label}."
            _uiState.update { it.copy(errorMessage = msg) }
            appendOutput("AI", msg, isError = true)
            return
        }

        activeAiJob?.cancel()
        activeAiJob = viewModelScope.launch {
            val provider = providerRepo.getDefaultOrFirst()
            if (provider == null) {
                val msg = "No AI provider configured. Connect an AI provider first."
                _uiState.update { it.copy(errorMessage = msg) }
                appendOutput("AI", msg, isError = true)
                return@launch
            }

            _uiState.update {
                it.copy(
                    isAiBusy = true,
                    aiStatusText = "Running AI ${action.label} via OpenCode…",
                    errorMessage = null,
                    statusBanner = null,
                )
            }
            appendOutput("AI", "Starting ${action.label} on ${tab.relativePath}…")

            val password = prefsRepo.ensureServerPassword()
            val prefs = prefsRepo.getSnapshot()
            val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
            if (rootfs.exists()) {
                openCodeClient.writeOpenCodeConfig(rootfs, providerRepo.getAll())
            }
            val plainKey = providerRepo.decryptApiKey(provider)
            if (plainKey.isNotBlank()) {
                openCodeClient.syncProviderCredential(
                    openCodeProviderId = provider.openCodeProviderId,
                    label = provider.name,
                    apiKey = plainKey,
                    port = health.port,
                    password = password,
                )
            }

            val sessionRes = openCodeClient.createSession(
                title = "Editor ${action.label}: ${tab.displayName}",
                openCodeProviderId = provider.openCodeProviderId,
                modelId = provider.modelId,
                directory = project?.linuxGuestPath,
                port = health.port,
                password = password,
            )
            if (!sessionRes.success || sessionRes.sessionId == null) {
                val err = sessionRes.error ?: "Could not start OpenCode session for ${action.label}."
                _uiState.update { it.copy(isAiBusy = false, aiStatusText = "", errorMessage = err) }
                appendOutput("AI", err, isError = true)
                return@launch
            }

            val prompt = buildAiActionPrompt(action, tab)
            val segments = LinkedHashMap<String, StringBuilder>()
            var failureMessage: String? = null

            openCodeClient.streamPrompt(
                sessionId = sessionRes.sessionId,
                promptText = prompt,
                port = health.port,
                password = password,
            ).collect { event ->
                when (event) {
                    is OpenCodeStreamEvent.Connected -> {
                        _uiState.update { it.copy(aiStatusText = "Waiting for a response…") }
                    }
                    is OpenCodeStreamEvent.Status -> {
                        _uiState.update { it.copy(aiStatusText = event.label) }
                    }
                    is OpenCodeStreamEvent.TextDelta -> {
                        val key = "${event.messageId}#${event.ordinal}"
                        segments.getOrPut(key) { StringBuilder() }.append(event.delta)
                        _uiState.update { it.copy(aiStatusText = "Streaming ${action.label}…") }
                    }
                    is OpenCodeStreamEvent.TextEnded -> {
                        val key = "${event.messageId}#${event.ordinal}"
                        segments[key] = StringBuilder(event.text)
                    }
                    is OpenCodeStreamEvent.Failed -> {
                        failureMessage = event.message
                    }
                    is OpenCodeStreamEvent.ReasoningStarted,
                    is OpenCodeStreamEvent.ReasoningDelta -> {
                        _uiState.update { it.copy(aiStatusText = "Reasoning for ${action.label}…") }
                    }
                    is OpenCodeStreamEvent.ToolStarted -> {
                        _uiState.update {
                            it.copy(aiStatusText = "Running ${event.name.ifBlank { "tool" }} for ${action.label}…")
                        }
                    }
                    is OpenCodeStreamEvent.PermissionAsked -> {
                        // Editor AI actions only return text/a proposed diff for review, so a
                        // permission prompt must never pause the turn with nobody to answer it:
                        // reject it and let the agent finish without that action.
                        _uiState.update { it.copy(aiStatusText = "Permission denied for ${event.action}…") }
                        var replyAttempt = 0
                        var replied = false
                        while (!replied && replyAttempt < 3) {
                            replied = openCodeClient.replyPermission(
                                sessionId = sessionRes.sessionId,
                                requestId = event.requestId,
                                decision = "reject",
                                message = "Editor AI actions run without user interaction. Continue without this action; return the result as text.",
                                port = health.port,
                                password = password,
                            ).isSuccess
                            replyAttempt++
                            if (!replied && replyAttempt < 3) delay(500L)
                        }
                        if (!replied) {
                            // Nobody can answer on this path: fail the action and cancel the
                            // stream instead of leaving isAiBusy spinning forever.
                            val msg = "OpenCode is waiting for a permission decision that could not be delivered."
                            _uiState.update { it.copy(isAiBusy = false, aiStatusText = "", errorMessage = msg) }
                            appendOutput("AI", msg, isError = true)
                            activeAiJob?.cancel()
                        }
                    }
                    is OpenCodeStreamEvent.FormCreated -> {
                        // Same rule as permissions above: nobody can answer a form here, so
                        // cancel it and let the agent continue instead of hanging the action.
                        _uiState.update { it.copy(aiStatusText = "Question cancelled…") }
                        openCodeClient.cancelForm(
                            sessionId = event.sessionId.ifBlank { sessionRes.sessionId },
                            formId = event.formId,
                            port = health.port,
                            password = password,
                        )
                    }
                    is OpenCodeStreamEvent.PermissionReplied,
                    is OpenCodeStreamEvent.ToolCalled,
                    is OpenCodeStreamEvent.ToolFinished,
                    is OpenCodeStreamEvent.ReasoningEnded,
                    is OpenCodeStreamEvent.UsageUpdated,
                    is OpenCodeStreamEvent.Completed,
                    is OpenCodeStreamEvent.Interrupted -> Unit
                }
            }

            val fullReply = segments.values.joinToString("\n\n") { it.toString() }.trim()
            if (failureMessage != null) {
                _uiState.update { it.copy(isAiBusy = false, aiStatusText = "", errorMessage = failureMessage) }
                appendOutput("AI", "${action.label} failed: $failureMessage", isError = true)
                return@launch
            }
            if (fullReply.isBlank()) {
                _uiState.update {
                    it.copy(isAiBusy = false, aiStatusText = "", errorMessage = "OpenCode returned an empty response.")
                }
                return@launch
            }

            checkExternalDiskChanges()

            if (!action.producesDiff) {
                _uiState.update {
                    it.copy(
                        isAiBusy = false,
                        aiStatusText = "",
                        aiExplanationTitle = "AI Explanation · ${tab.displayName}",
                        aiExplanationText = fullReply,
                    )
                }
                appendOutput("AI", "Completed Explain for ${tab.displayName}.")
            } else {
                val proposed = LineDiffEngine.extractProposedCode(fullReply)
                presentProposedDiff(
                    tabId = tab.id,
                    title = "AI ${action.label} · ${tab.displayName}",
                    subtitle = "Review changes carefully before applying to editor buffer.",
                    proposedContent = proposed,
                )
                _uiState.update { it.copy(isAiBusy = false, aiStatusText = "") }
                appendOutput("AI", "Prepared ${action.label} diff for ${tab.displayName}.")
            }
        }
    }

    fun cancelAiAction() {
        activeAiJob?.cancel()
        activeAiJob = null
        _uiState.update { it.copy(isAiBusy = false, aiStatusText = "") }
    }

    fun presentProposedDiff(
        tabId: String,
        title: String,
        subtitle: String,
        proposedContent: String,
    ) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val diff = LineDiffEngine.computeLineDiff(tab.content, proposedContent)
        _uiState.update {
            it.copy(
                pendingDiff = PendingEditorDiff(
                    tabId = tab.id,
                    title = title,
                    subtitle = subtitle,
                    originalContent = tab.content,
                    proposedContent = proposedContent,
                    diff = diff,
                    isExternalReloadDiff = false,
                )
            )
        }
    }

    fun applyPendingDiff() {
        val pending = _uiState.value.pendingDiff ?: return
        val tab = _uiState.value.tabs.firstOrNull { it.id == pending.tabId } ?: return
        if (pending.isExternalReloadDiff) {
            reloadTabFromDisk(tab.id)
            return
        }
        val updated = tab.copy(
            content = pending.proposedContent,
            isDirty = pending.proposedContent != tab.savedDiskContent,
            lastApplyWasUndoableDiff = true,
            contentVersion = tab.contentVersion + 1,
            problems = computeStaticProblems(tab.relativePath, pending.proposedContent),
        )
        replaceTab(updated)
        _uiState.update {
            it.copy(
                pendingDiff = null,
                statusBanner = "Applied diff (+${pending.diff.addedCount}/-${pending.diff.removedCount}) to ${tab.displayName}. Undo (Ctrl+Z) or Save when ready.",
            )
        }
        appendOutput("DIFF", "Applied ${pending.title} (+${pending.diff.addedCount}/-${pending.diff.removedCount}).")
    }

    fun rejectPendingDiff() {
        val pending = _uiState.value.pendingDiff ?: return
        _uiState.update {
            it.copy(
                pendingDiff = null,
                statusBanner = "Rejected proposed changes. Buffer left untouched.",
            )
        }
        appendOutput("DIFF", "Rejected ${pending.title}.")
    }

    fun dismissExplanation() {
        _uiState.update { it.copy(aiExplanationTitle = null, aiExplanationText = null) }
    }

    // -------------------------------------------------------------------------
    // Editor Preferences, Cursor, Search & Bottom Panel UI State
    // -------------------------------------------------------------------------

    fun setThemePreset(preset: EditorThemePreset) {
        _uiState.update { it.copy(themePreset = preset) }
        persistPreferencesAsync()
    }

    fun setFontFamily(family: EditorFontFamily) {
        _uiState.update { it.copy(fontFamily = family) }
        persistPreferencesAsync()
    }

    fun adjustFontSize(deltaSp: Float) {
        _uiState.update { state ->
            val clamped = (state.fontSizeSp + deltaSp).coerceIn(10f, 28f)
            state.copy(fontSizeSp = clamped)
        }
        persistPreferencesAsync(syncSettingsFontSize = true)
    }

    fun onPinchFontSize(newSizeSp: Float) {
        val clamped = newSizeSp.coerceIn(10f, 28f)
        if (kotlin.math.abs(_uiState.value.fontSizeSp - clamped) < 0.25f) return
        _uiState.update { it.copy(fontSizeSp = clamped) }
        persistPreferencesAsync(syncSettingsFontSize = true)
    }

    fun setTabWidth(width: Int) {
        _uiState.update { it.copy(tabWidth = width.coerceIn(2, 8)) }
        persistPreferencesAsync()
    }

    fun toggleWordWrap() {
        _uiState.update { it.copy(wordWrap = !it.wordWrap) }
        persistPreferencesAsync()
    }

    fun toggleShowWhitespace() {
        _uiState.update { it.copy(showWhitespace = !it.showWhitespace) }
        persistPreferencesAsync()
    }

    fun toggleLineNumbers() {
        _uiState.update { it.copy(showLineNumbers = !it.showLineNumbers) }
        persistPreferencesAsync()
    }

    fun updateCursorPosition(line: Int, column: Int) {
        _uiState.update {
            it.copy(
                activeCursorLine = line.coerceAtLeast(1),
                activeCursorColumn = column.coerceAtLeast(1),
            )
        }
    }

    fun toggleSearchBar() {
        _uiState.update { state ->
            val nextVisible = !state.searchBarVisible
            state.copy(
                searchBarVisible = nextVisible,
                searchRegexError = if (!nextVisible) null else validateRegexError(state.searchQuery, state.searchRegex),
                searchMatchCount = if (!nextVisible) 0 else state.searchMatchCount,
                searchCurrentIndex = if (!nextVisible) -1 else state.searchCurrentIndex,
            )
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                searchRegexError = validateRegexError(query, state.searchRegex),
            )
        }
    }

    fun setReplaceQuery(query: String) {
        _uiState.update { it.copy(replaceQuery = query) }
    }

    fun toggleSearchCaseSensitive() {
        _uiState.update { it.copy(searchCaseSensitive = !it.searchCaseSensitive) }
    }

    fun toggleSearchWholeWord() {
        _uiState.update { state ->
            val nextWholeWord = !state.searchWholeWord
            state.copy(
                searchWholeWord = nextWholeWord,
                searchRegexError = validateRegexError(state.searchQuery, state.searchRegex),
            )
        }
    }

    fun toggleSearchRegex() {
        _uiState.update { state ->
            val nextRegex = !state.searchRegex
            state.copy(
                searchRegex = nextRegex,
                searchRegexError = validateRegexError(state.searchQuery, nextRegex),
            )
        }
    }

    fun updateSearchStats(currentIndex: Int, totalCount: Int) {
        _uiState.update {
            it.copy(
                searchCurrentIndex = currentIndex,
                searchMatchCount = totalCount.coerceAtLeast(0),
            )
        }
    }

    fun effectiveSearchPattern(): String {
        val state = _uiState.value
        val q = state.searchQuery
        if (q.isEmpty()) return ""
        return when {
            state.searchWholeWord && state.searchRegex -> "\\b(?:$q)\\b"
            state.searchWholeWord -> "\\b${Regex.escape(q)}\\b"
            else -> q
        }
    }

    private fun validateRegexError(query: String, isRegex: Boolean): String? {
        if (!isRegex || query.isEmpty()) return null
        return runCatching {
            Regex(query)
            null
        }.getOrElse { err ->
            err.message?.lineSequence()?.firstOrNull()?.take(80) ?: "Invalid regular expression"
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null, errorMessage = null) }
    }

    fun appendOutput(tag: String, message: String, isError: Boolean = false) {
        val line = EditorOutputLine(
            timestamp = timeFmt.format(Date()),
            tag = tag,
            message = message,
            isError = isError,
        )
        _uiState.update { state ->
            state.copy(outputLogs = (state.outputLogs + line).takeLast(300))
        }
    }

    private fun replaceTab(updated: EditorTabState) {
        _uiState.update { state ->
            state.copy(tabs = state.tabs.map { if (it.id == updated.id) updated else it })
        }
    }

    private fun persistPreferencesAsync(syncSettingsFontSize: Boolean = false) {
        val state = _uiState.value
        val snapshot = PersistedEditorPreferences(
            themePreset = state.themePreset,
            fontFamily = state.fontFamily,
            fontSizeSp = state.fontSizeSp,
            tabWidth = state.tabWidth,
            wordWrap = state.wordWrap,
            showWhitespace = state.showWhitespace,
            showLineNumbers = state.showLineNumbers,
        )
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { workspaceStore.savePreferences(snapshot) }
            if (syncSettingsFontSize) {
                runCatching { prefsRepo.setEditorFontSizeSp(state.fontSizeSp.roundToInt().coerceIn(10, 24)) }
            }
        }
    }

    private fun persistProjectStateAsync() {
        val state = _uiState.value
        val projectId = state.project?.id ?: return
        val projState = PersistedProjectEditorState(
            expandedDirs = state.explorer.expandedDirs,
            recentFiles = state.explorer.recentFiles,
            openTabPaths = state.tabs.map { it.relativePath },
            activeTabPath = state.activeTab?.relativePath,
        )
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { workspaceStore.saveProjectState(projectId, projState) }
        }
    }

    private fun buildAiActionPrompt(action: EditorAiAction, tab: EditorTabState): String {
        val instruction = when (action) {
            EditorAiAction.EXPLAIN ->
                "Explain clearly what `${tab.relativePath}` does, highlight any subtle bugs or edge cases, and do NOT modify files on disk."
            EditorAiAction.FIX ->
                "Fix any bugs or syntax issues in `${tab.relativePath}`. Do NOT directly write to disk; reply ONLY with the complete corrected file inside a single fenced code block."
            EditorAiAction.REFACTOR ->
                "Refactor `${tab.relativePath}` for clarity, safety, and maintainability while preserving behavior. Do NOT directly write to disk; reply ONLY with the complete refactored file inside a single fenced code block."
            EditorAiAction.TESTS ->
                "Write comprehensive unit tests for `${tab.relativePath}`. Do NOT directly write to disk; reply ONLY with the complete test file or updated file inside a single fenced code block."
        }
        return buildString {
            appendLine(instruction)
            appendLine()
            appendLine("File: ${tab.relativePath}")
            appendLine("```${tab.extension}")
            appendLine(tab.content)
            appendLine("```")
        }
    }
}
