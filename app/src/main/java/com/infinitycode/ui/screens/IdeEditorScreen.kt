package com.infinitycode.ui.screens

import android.content.Context
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FindReplace
import androidx.compose.material.icons.rounded.MenuOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.data.db.ProjectTemplate
import com.infinitycode.editor.EditorExplorerEngine
import com.infinitycode.editor.EditorFileKind
import com.infinitycode.editor.EditorFontFamily
import com.infinitycode.editor.EditorThemePreset
import com.infinitycode.editor.antigem.AntiGemLanguages
import com.infinitycode.editor.ide.EditorDraftRecovery
import com.infinitycode.editor.ide.RecoveryChoice
import com.infinitycode.engine.LinuxFileItem
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.EditorAiAction
import com.infinitycode.viewmodel.EditorTabState
import com.infinitycode.viewmodel.EditorUiState
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorSearcher
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Stage 1 IDE editor: path bar, always-available project sidebar, dirty tab strip, find/replace,
 * image and HTML preview, unified diff review and draft recovery. It drives the existing
 * [EditorUiState]/EditorViewModel contract, so saving, external-change protection, AI diffs and
 * project operations behave exactly as before.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun IdeEditorScreen(
    state: EditorUiState,
    onBack: () -> Unit,
    onOpenFiles: () -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onContentEdited: (String, String) -> Unit,
    onSave: () -> Unit,
    onCheckExternalChanges: () -> Unit,
    onInspectExternalDiff: (String) -> Unit,
    onReloadFromDisk: (String) -> Unit,
    onKeepLocalEdits: (String) -> Unit,
    onForceLoadLargeFile: (String) -> Unit,
    onRunAiAction: (EditorAiAction) -> Unit,
    onCancelAiAction: () -> Unit,
    onApplyDiff: () -> Unit,
    onRejectDiff: () -> Unit,
    onDismissExplanation: () -> Unit,
    onSetTheme: (EditorThemePreset) -> Unit,
    onAdjustFontSize: (Float) -> Unit,
    onToggleLineNumbers: () -> Unit,
    onToggleSearchBar: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onReplaceQueryChange: (String) -> Unit,
    onToggleCaseSensitive: () -> Unit,
    onToggleRegex: () -> Unit,
    onDismissBanner: () -> Unit,
    projects: List<ProjectEntity> = emptyList(),
    onSelectProject: (ProjectEntity) -> Unit = {},
    onCreateProject: (String, ProjectTemplate) -> Unit = { _, _ -> },
    onSetFontFamily: (EditorFontFamily) -> Unit = {},
    onPinchFontSizeChanged: (Float) -> Unit = {},
    onSetTabWidth: (Int) -> Unit = {},
    onToggleWordWrap: () -> Unit = {},
    onToggleShowWhitespace: () -> Unit = {},
    onToggleWholeWord: () -> Unit = {},
    onSearchStatsChanged: (Int, Int) -> Unit = { _, _ -> },
    onCursorPositionChanged: (Int, Int) -> Unit = { _, _ -> },
    onOpenExplorerFile: (String) -> Unit = {},
    onRefreshExplorer: () -> Unit = {},
    onToggleExplorerFolder: (String) -> Unit = {},
    onCreateExplorerFile: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onCreateExplorerFolder: (String, String) -> Unit = { _, _ -> },
    onImportFileFromAndroid: () -> Unit = {},
    onImportFolderFromAndroid: () -> Unit = {},
    onGoToFileQueryChange: (String) -> Unit = {},
    onToggleIncludeIgnored: () -> Unit = {},
    onRenameExplorerEntry: (String, String) -> Unit = { _, _ -> },
    onDuplicateExplorerEntry: (String) -> Unit = {},
    onRequestDeleteExplorerEntry: (LinuxFileItem) -> Unit = {},
    onConfirmForceDirtyDelete: () -> Unit = {},
    onDismissDirtyDeletePrompt: () -> Unit = {},
    onOpenInTerminalHere: (String) -> Unit = {},
    onRevealInFileManager: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val activeTab = state.activeTab
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val draftStore = remember { IdeDraftStore(context) }

    var editorRef by remember { mutableStateOf<CodeEditor?>(null) }
    var overflowExpanded by remember { mutableStateOf(false) }
    var settingsVisible by remember { mutableStateOf(false) }
    var closeDirtyTab by remember { mutableStateOf<EditorTabState?>(null) }
    var newProjectVisible by remember { mutableStateOf(false) }
    var previewHtml by remember(activeTab?.id) { mutableStateOf(false) }
    var recovery by remember { mutableStateOf<DraftRecoveryPrompt?>(null) }
    var newFileParentDir by remember { mutableStateOf<String?>(null) }
    var newFolderParentDir by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<LinuxFileItem?>(null) }
    var deleteTarget by remember { mutableStateOf<LinuxFileItem?>(null) }
    val draftChecked = remember { mutableSetOf<String>() }

    val tabDisplayTitles = remember(state.tabs) {
        EditorExplorerEngine.computeTabDisplayTitles(state.tabs.map { it.relativePath })
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onCheckExternalChanges()
                onRefreshExplorer()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Apply Sora search highlighting whenever the query or options change.
    LaunchedEffect(
        editorRef,
        state.searchBarVisible,
        state.searchQuery,
        state.searchCaseSensitive,
        state.searchWholeWord,
        state.searchRegex,
        state.searchRegexError,
        activeTab?.id,
        activeTab?.contentVersion,
    ) {
        val editor = editorRef ?: return@LaunchedEffect
        if (!state.searchBarVisible || state.searchQuery.isEmpty() || state.searchRegexError != null) {
            runCatching { editor.searcher.stopSearch() }
            onSearchStatsChanged(-1, 0)
        } else {
            val useRegex = state.searchRegex || state.searchWholeWord
            val pattern = when {
                state.searchWholeWord && state.searchRegex -> "\\b(?:${state.searchQuery})\\b"
                state.searchWholeWord -> "\\b${Regex.escape(state.searchQuery)}\\b"
                else -> state.searchQuery
            }
            val opts = EditorSearcher.SearchOptions(!state.searchCaseSensitive, useRegex)
            runCatching { editor.searcher.search(pattern, opts) }
        }
    }

    // Persist a small draft ~600 ms after the last edit, and clear it once the tab is clean.
    LaunchedEffect(activeTab?.id, activeTab?.content, activeTab?.isDirty) {
        val tab = activeTab ?: return@LaunchedEffect
        if (tab.fileKind != EditorFileKind.TEXT || tab.isLargeFileReadOnly) return@LaunchedEffect
        if (!tab.isDirty) {
            draftStore.clear(tab.projectId, tab.relativePath)
            return@LaunchedEffect
        }
        delay(600)
        draftStore.save(tab.projectId, tab.relativePath, tab.content, tab.savedDiskContent)
    }

    // On first open of a tab, offer a draft left by a crash or process death.
    LaunchedEffect(activeTab?.id, activeTab?.fileKind) {
        val tab = activeTab ?: return@LaunchedEffect
        if (tab.fileKind != EditorFileKind.TEXT || !draftChecked.add(tab.id)) return@LaunchedEffect
        if (tab.isDirty) return@LaunchedEffect
        val stored = draftStore.load(tab.projectId, tab.relativePath) ?: return@LaunchedEffect
        val choice = EditorDraftRecovery.decide(stored.draft, stored.lastSaved, tab.content)
        if (choice == RecoveryChoice.RESTORE_DRAFT || choice == RecoveryChoice.CONFLICT) {
            recovery = DraftRecoveryPrompt(tab, stored.draft, choice)
        } else {
            draftStore.clear(tab.projectId, tab.relativePath)
        }
    }

    fun copyPath(path: String) {
        clipboard.setText(AnnotatedString(path))
    }

    closeDirtyTab?.let { tab ->
        AlertDialog(
            onDismissRequest = { closeDirtyTab = null },
            title = { Text(stringResource(com.infinitycode.R.string.ide_editor_unsaved_title)) },
            text = { Text(stringResource(com.infinitycode.R.string.ide_editor_unsaved_message, tab.displayName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        closeDirtyTab = null
                        draftStore.clear(tab.projectId, tab.relativePath)
                        onCloseTab(tab.id)
                    },
                ) { Text(stringResource(com.infinitycode.R.string.ide_editor_discard_close), color = ErrorRed) }
            },
            dismissButton = {
                TextButton(onClick = { closeDirtyTab = null }) {
                    Text(stringResource(com.infinitycode.R.string.ide_editor_cancel))
                }
            },
        )
    }

    recovery?.let { prompt ->
        AlertDialog(
            onDismissRequest = {
                draftStore.clear(prompt.tab.projectId, prompt.tab.relativePath)
                recovery = null
            },
            title = { Text(stringResource(com.infinitycode.R.string.ide_editor_draft_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(
                            com.infinitycode.R.string.ide_editor_draft_message,
                            prompt.tab.displayName,
                        )
                    )
                    if (prompt.choice == RecoveryChoice.CONFLICT) {
                        Text(
                            stringResource(com.infinitycode.R.string.ide_editor_draft_conflict),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onContentEdited(prompt.tab.id, prompt.draft)
                        recovery = null
                    },
                ) { Text(stringResource(com.infinitycode.R.string.ide_editor_restore_draft)) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        draftStore.clear(prompt.tab.projectId, prompt.tab.relativePath)
                        recovery = null
                    },
                ) { Text(stringResource(com.infinitycode.R.string.ide_editor_keep_disk)) }
            },
        )
    }

    if (settingsVisible) {
        EditorSettingsDialog(
            state = state,
            onSetTheme = onSetTheme,
            onSetFontFamily = onSetFontFamily,
            onAdjustFontSize = onAdjustFontSize,
            onSetTabWidth = onSetTabWidth,
            onToggleWordWrap = onToggleWordWrap,
            onToggleShowWhitespace = onToggleShowWhitespace,
            onToggleLineNumbers = onToggleLineNumbers,
            onDismiss = { settingsVisible = false },
        )
    }

    if (newProjectVisible) {
        IdeNewProjectDialog(
            onDismiss = { newProjectVisible = false },
            onCreate = { name, template ->
                newProjectVisible = false
                onCreateProject(name, template)
            },
        )
    }

    newFileParentDir?.let { parentDir ->
        EditorNewFileDialog(
            targetFolderRelPath = parentDir,
            onCreate = { name, useTemplate ->
                newFileParentDir = null
                onCreateExplorerFile(parentDir, name, useTemplate)
            },
            onDismiss = { newFileParentDir = null },
        )
    }

    newFolderParentDir?.let { parentDir ->
        EditorNewFolderDialog(
            targetFolderRelPath = parentDir,
            onCreate = { name ->
                newFolderParentDir = null
                onCreateExplorerFolder(parentDir, name)
            },
            onDismiss = { newFolderParentDir = null },
        )
    }

    renameTarget?.let { target ->
        EditorRenameDialog(
            currentName = target.name,
            onRename = { newName ->
                renameTarget = null
                onRenameExplorerEntry(target.relativePath, newName)
            },
            onDismiss = { renameTarget = null },
        )
    }

    deleteTarget?.let { target ->
        EditorDeleteConfirmDialog(
            displayName = target.name,
            isDirectory = target.isDirectory,
            onConfirm = {
                deleteTarget = null
                onRequestDeleteExplorerEntry(target)
            },
            onDismiss = { deleteTarget = null },
        )
    }

    state.pendingDirtyDeletePrompt?.let { prompt ->
        EditorDirtyDeleteDialog(
            prompt = prompt,
            onForceDelete = onConfirmForceDirtyDelete,
            onDismiss = onDismissDirtyDeletePrompt,
        )
    }

    state.pendingDiff?.let { pending ->
        EditorDiffReviewDialog(
            pending = pending,
            onApply = onApplyDiff,
            onReject = onRejectDiff,
        )
    }

    if (state.aiExplanationTitle != null && state.aiExplanationText != null) {
        AlertDialog(
            onDismissRequest = onDismissExplanation,
            title = { Text(state.aiExplanationTitle) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = state.aiExplanationText,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissExplanation) {
                    Text(stringResource(com.infinitycode.R.string.ide_editor_cancel))
                }
            },
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            EditorExplorerDrawerSheet(
                activeProject = state.project,
                projects = projects,
                activeFileRelPath = activeTab?.relativePath,
                explorer = state.explorer,
                onSelectProject = onSelectProject,
                onRefresh = onRefreshExplorer,
                onOpenFile = onOpenExplorerFile,
                onToggleFolder = onToggleExplorerFolder,
                onRequestNewFile = { newFileParentDir = it },
                onRequestNewFolder = { newFolderParentDir = it },
                onImportFileFromAndroid = onImportFileFromAndroid,
                onImportFolderFromAndroid = onImportFolderFromAndroid,
                onGoToFileQueryChange = onGoToFileQueryChange,
                onToggleIncludeIgnored = onToggleIncludeIgnored,
                onRequestRename = { renameTarget = it },
                onDuplicateEntry = onDuplicateExplorerEntry,
                onRequestDelete = { deleteTarget = it },
                onCopyPath = { copyPath(it) },
                onOpenInTerminalHere = onOpenInTerminalHere,
                onRevealInFileManager = onRevealInFileManager,
            )
        },
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                // Edge-to-edge: keep the path bar below the status bar and the status
                // strip above the navigation/gesture bar on every device.
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding(),
        ) {
            // Path bar + primary actions
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("ide_editor_back"),
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                IconButton(
                    onClick = { coroutineScope.launch { drawerState.open() } },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("ide_editor_sidebar"),
                ) {
                    Icon(
                        Icons.Rounded.MenuOpen,
                        contentDescription = stringResource(com.infinitycode.R.string.ide_editor_explorer),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.project?.name ?: stringResource(com.infinitycode.R.string.ide_editor_no_project),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = activeTab?.relativePath ?: stringResource(com.infinitycode.R.string.ide_editor_no_file),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (activeTab?.extension?.lowercase() in setOf("html", "htm")) {
                    IconButton(
                        onClick = { previewHtml = !previewHtml },
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Icon(
                            if (previewHtml) Icons.Rounded.Code else Icons.Rounded.Visibility,
                            contentDescription = stringResource(com.infinitycode.R.string.ide_editor_html_preview_desc),
                            tint = if (previewHtml) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(
                    onClick = onSave,
                    enabled = activeTab != null && activeTab.isDirty && !activeTab.isLargeFileReadOnly,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("ide_editor_save"),
                ) {
                    Icon(
                        Icons.Rounded.Save,
                        contentDescription = stringResource(com.infinitycode.R.string.ide_editor_save),
                        tint = if (activeTab?.isDirty == true) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    IconButton(
                        onClick = { overflowExpanded = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("ide_editor_more"),
                    ) {
                        Icon(
                            Icons.Rounded.MoreVert,
                            contentDescription = stringResource(com.infinitycode.R.string.ide_editor_more),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    val canEdit = activeTab != null &&
                        activeTab.fileKind == EditorFileKind.TEXT &&
                        !activeTab.isLargeFileReadOnly
                    DropdownMenu(expanded = overflowExpanded, onDismissRequest = { overflowExpanded = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(com.infinitycode.R.string.ide_editor_save)) },
                            leadingIcon = { Icon(Icons.Rounded.Save, contentDescription = null) },
                            enabled = activeTab?.isDirty == true,
                            onClick = {
                                overflowExpanded = false
                                onSave()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(com.infinitycode.R.string.ide_editor_find)) },
                            leadingIcon = { Icon(Icons.Rounded.FindReplace, contentDescription = null) },
                            enabled = canEdit,
                            onClick = {
                                overflowExpanded = false
                                onToggleSearchBar()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(com.infinitycode.R.string.ide_editor_undo)) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null) },
                            enabled = canEdit,
                            onClick = {
                                overflowExpanded = false
                                runCatching { editorRef?.undo() }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(com.infinitycode.R.string.ide_editor_redo)) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = null) },
                            enabled = canEdit,
                            onClick = {
                                overflowExpanded = false
                                runCatching { editorRef?.redo() }
                            },
                        )
                        HorizontalDivider()
                        Text(
                            text = stringResource(com.infinitycode.R.string.ide_editor_ai_actions),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp),
                        )
                        EditorAiAction.entries.forEach { action ->
                            DropdownMenuItem(
                                text = { Text("AI ${action.label}") },
                                leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
                                enabled = canEdit && !state.isAiBusy,
                                onClick = {
                                    overflowExpanded = false
                                    onRunAiAction(action)
                                },
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(stringResource(com.infinitycode.R.string.ide_editor_settings)) },
                            leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                            onClick = {
                                overflowExpanded = false
                                settingsVisible = true
                            },
                        )
                    }
                }
            }
            }

            // Tabs
            if (state.tabs.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    state.tabs.forEach { tab ->
                        val selected = tab.id == activeTab?.id
                        val title = tabDisplayTitles[tab.relativePath] ?: tab.displayName
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant,
                            ),
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .clickable { onSelectTab(tab.id) },
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (tab.isDirty) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)),
                                    )
                                }
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (tab.externalChangeDetected) WarningAmber
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                IconButton(
                                    onClick = {
                                        if (tab.isDirty) closeDirtyTab = tab else onCloseTab(tab.id)
                                    },
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = stringResource(com.infinitycode.R.string.terminal_close_tab),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                }
            }

            if (state.searchBarVisible && activeTab?.fileKind == EditorFileKind.TEXT) {
                EditorFindReplaceBar(
                    state = state,
                    onSearchQueryChange = onSearchQueryChange,
                    onReplaceQueryChange = onReplaceQueryChange,
                    onToggleCaseSensitive = onToggleCaseSensitive,
                    onToggleWholeWord = onToggleWholeWord,
                    onToggleRegex = onToggleRegex,
                    onFindPrevious = {
                        runCatching {
                            editorRef?.searcher?.let { s ->
                                s.gotoPrevious()
                                onSearchStatsChanged(s.currentMatchedPositionIndex, s.matchedPositionCount)
                            }
                        }
                    },
                    onFindNext = {
                        runCatching {
                            editorRef?.searcher?.let { s ->
                                s.gotoNext()
                                onSearchStatsChanged(s.currentMatchedPositionIndex, s.matchedPositionCount)
                            }
                        }
                    },
                    onReplaceOne = {
                        runCatching {
                            editorRef?.searcher?.let { s ->
                                s.replaceCurrentMatch(state.replaceQuery)
                                onSearchStatsChanged(s.currentMatchedPositionIndex, s.matchedPositionCount)
                            }
                        }
                    },
                    onReplaceAll = {
                        runCatching {
                            editorRef?.searcher?.let { s ->
                                s.replaceAll(state.replaceQuery)
                                onSearchStatsChanged(-1, 0)
                            }
                        }
                    },
                    onClose = onToggleSearchBar,
                )
            }

            if (state.isAiBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = state.aiStatusText.ifBlank {
                                stringResource(com.infinitycode.R.string.ide_editor_ai_actions)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onCancelAiAction) {
                            Text(stringResource(com.infinitycode.R.string.ide_editor_cancel))
                        }
                    }
                }
            }

            activeTab?.takeIf { it.externalChangeDetected }?.let { tab ->
                Surface(
                    color = WarningAmber.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = WarningAmber)
                            Text(
                                stringResource(com.infinitycode.R.string.ide_editor_external_change),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { onInspectExternalDiff(tab.id) }) {
                                Text(stringResource(com.infinitycode.R.string.ide_editor_view_diff))
                            }
                            TextButton(onClick = { onReloadFromDisk(tab.id) }) {
                                Text(stringResource(com.infinitycode.R.string.ide_editor_reload))
                            }
                            TextButton(onClick = { onKeepLocalEdits(tab.id) }) {
                                Text(stringResource(com.infinitycode.R.string.ide_editor_keep_mine))
                            }
                        }
                    }
                }
            }

            state.statusBanner?.let { banner ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = banner,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                        TextButton(onClick = onDismissBanner) {
                            Text(stringResource(com.infinitycode.R.string.ide_editor_cancel))
                        }
                    }
                }
            }

            state.errorMessage?.let { error ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            // Content
            Box(modifier = Modifier.weight(1f)) {
                when {
                    state.project == null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = stringResource(com.infinitycode.R.string.ide_editor_no_project),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { coroutineScope.launch { drawerState.open() } }) {
                                    Text(stringResource(com.infinitycode.R.string.ide_editor_open_project))
                                }
                                TextButton(onClick = { newProjectVisible = true }) {
                                    Text(stringResource(com.infinitycode.R.string.ide_editor_new_project))
                                }
                            }
                        }
                    }
                    activeTab == null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = stringResource(com.infinitycode.R.string.ide_editor_no_file),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = stringResource(com.infinitycode.R.string.ide_editor_no_file_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    activeTab.fileKind == EditorFileKind.IMAGE -> {
                        EditorImagePreview(
                            tab = activeTab,
                            onRevealInFileManager = {
                                onRevealInFileManager(activeTab.relativePath.substringBeforeLast('/', ""))
                            },
                        )
                    }
                    activeTab.fileKind == EditorFileKind.BINARY -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = stringResource(com.infinitycode.R.string.ide_editor_binary),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = activeTab.binaryNoticeMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            TextButton(
                                onClick = {
                                    onRevealInFileManager(activeTab.relativePath.substringBeforeLast('/', ""))
                                },
                            ) {
                                Text(stringResource(com.infinitycode.R.string.ide_editor_open_project))
                            }
                        }
                    }
                    activeTab.extension.lowercase() in setOf("html", "htm") && previewHtml -> {
                        HtmlPreview(
                            file = File(activeTab.hostRootPath, activeTab.relativePath),
                        )
                    }
                    else -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (activeTab.isLargeFileReadOnly) {
                                Surface(
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(com.infinitycode.R.string.ide_editor_read_only_preview),
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(onClick = { onForceLoadLargeFile(activeTab.relativePath) }) {
                                            Text(stringResource(com.infinitycode.R.string.ide_editor_load_full))
                                        }
                                    }
                                }
                            }
                            key(activeTab.id) {
                                AntiGemCodeEditorHost(
                                    tab = activeTab,
                                    themePreset = state.themePreset,
                                    fontFamily = state.fontFamily,
                                    fontSizeSp = state.fontSizeSp,
                                    tabWidth = state.tabWidth,
                                    wordWrap = state.wordWrap,
                                    showWhitespace = state.showWhitespace,
                                    showLineNumbers = state.showLineNumbers,
                                    onEditorReady = { editorRef = it },
                                    onTextChanged = { updated -> onContentEdited(activeTab.id, updated) },
                                    onCursorChanged = onCursorPositionChanged,
                                    onSearchStatsChanged = onSearchStatsChanged,
                                    onPinchFontSizeChanged = onPinchFontSizeChanged,
                                )
                            }
                        }
                    }
                }
            }

            // Status strip
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = activeTab?.let { AntiGemLanguages.labelFor(it.extension) }.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(
                            com.infinitycode.R.string.ide_editor_cursor,
                            state.activeCursorLine,
                            state.activeCursorColumn,
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        }
    }
}

private data class DraftRecoveryPrompt(
    val tab: EditorTabState,
    val draft: String,
    val choice: RecoveryChoice,
)

private data class StoredDraft(val draft: String, val lastSaved: String)

/** Minimal crash-safe draft store keyed by project + relative path. */
private class IdeDraftStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(projectId: String, relativePath: String, draft: String, lastSaved: String) {
        val key = keyFor(projectId, relativePath)
        prefs.edit()
            .putString("$key#draft", draft)
            .putString("$key#saved", lastSaved)
            .apply()
    }

    fun load(projectId: String, relativePath: String): StoredDraft? {
        val key = keyFor(projectId, relativePath)
        val draft = prefs.getString("$key#draft", null) ?: return null
        val saved = prefs.getString("$key#saved", null) ?: return null
        return StoredDraft(draft, saved)
    }

    fun clear(projectId: String, relativePath: String) {
        val key = keyFor(projectId, relativePath)
        prefs.edit().remove("$key#draft").remove("$key#saved").apply()
    }

    private fun keyFor(projectId: String, relativePath: String): String = "$projectId::$relativePath"

    private companion object {
        const val PREFS = "infinity_editor_drafts"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IdeNewProjectDialog(
    onDismiss: () -> Unit,
    onCreate: (String, ProjectTemplate) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var template by remember { mutableStateOf(ProjectTemplate.BLANK) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(com.infinitycode.R.string.ide_editor_new_project)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    label = { Text(stringResource(com.infinitycode.R.string.ide_editor_project_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(com.infinitycode.R.string.ide_editor_template),
                    style = MaterialTheme.typography.labelMedium,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProjectTemplate.entries.forEach { entry ->
                        FilterChip(
                            selected = entry == template,
                            onClick = { template = entry },
                            label = { Text(entry.displayName) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotBlank()) onCreate(name.trim(), template) },
                enabled = name.isNotBlank(),
            ) { Text(stringResource(com.infinitycode.R.string.ide_editor_create)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(com.infinitycode.R.string.ide_editor_cancel))
            }
        },
    )
}

@Composable
private fun HtmlPreview(file: File) {
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    val targetUrl = remember(file.absolutePath) { Uri.fromFile(file).toString() }
    val fileStamp = if (file.exists()) file.lastModified() else 0L
    val lastLoadedStamp = remember(file.absolutePath) { mutableStateOf(-1L) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef.value?.let { web ->
                runCatching { web.stopLoading() }
                runCatching { web.destroy() }
            }
            webViewRef.value = null
        }
    }

    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                settings.allowFileAccess = true
                settings.allowContentAccess = false
                @Suppress("DEPRECATION")
                settings.allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                settings.allowUniversalAccessFromFileURLs = false
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: android.webkit.WebResourceRequest?,
                    ): Boolean {
                        val reqUrl = request?.url?.toString().orEmpty()
                        return reqUrl != targetUrl
                    }
                }
                webViewRef.value = this
            }
        },
        update = { web ->
            if (web.url != targetUrl || lastLoadedStamp.value != fileStamp) {
                lastLoadedStamp.value = fileStamp
                web.loadUrl(targetUrl)
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}
