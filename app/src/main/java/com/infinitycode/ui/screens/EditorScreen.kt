package com.infinitycode.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MenuOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import com.infinitycode.engine.LinuxFileItem
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.EditorAiAction
import com.infinitycode.viewmodel.EditorTabState
import com.infinitycode.viewmodel.EditorUiState
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorSearcher
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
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
    ideMode: Boolean = false,
    onCreateProject: (String, ProjectTemplate) -> Unit = { _, _ -> },
) {
    if (ideMode) {
        IdeEditorScreen(
            state = state,
            onBack = onBack,
            onOpenFiles = onOpenFiles,
            onSelectTab = onSelectTab,
            onCloseTab = onCloseTab,
            onContentEdited = onContentEdited,
            onSave = onSave,
            onCheckExternalChanges = onCheckExternalChanges,
            onInspectExternalDiff = onInspectExternalDiff,
            onReloadFromDisk = onReloadFromDisk,
            onKeepLocalEdits = onKeepLocalEdits,
            onForceLoadLargeFile = onForceLoadLargeFile,
            onRunAiAction = onRunAiAction,
            onCancelAiAction = onCancelAiAction,
            onApplyDiff = onApplyDiff,
            onRejectDiff = onRejectDiff,
            onDismissExplanation = onDismissExplanation,
            onSetTheme = onSetTheme,
            onAdjustFontSize = onAdjustFontSize,
            onToggleLineNumbers = onToggleLineNumbers,
            onToggleSearchBar = onToggleSearchBar,
            onSearchQueryChange = onSearchQueryChange,
            onReplaceQueryChange = onReplaceQueryChange,
            onToggleCaseSensitive = onToggleCaseSensitive,
            onToggleRegex = onToggleRegex,
            onDismissBanner = onDismissBanner,
            projects = projects,
            onSelectProject = onSelectProject,
            onCreateProject = onCreateProject,
            onSetFontFamily = onSetFontFamily,
            onPinchFontSizeChanged = onPinchFontSizeChanged,
            onSetTabWidth = onSetTabWidth,
            onToggleWordWrap = onToggleWordWrap,
            onToggleShowWhitespace = onToggleShowWhitespace,
            onToggleWholeWord = onToggleWholeWord,
            onSearchStatsChanged = onSearchStatsChanged,
            onCursorPositionChanged = onCursorPositionChanged,
            onOpenExplorerFile = onOpenExplorerFile,
            onRefreshExplorer = onRefreshExplorer,
            onToggleExplorerFolder = onToggleExplorerFolder,
            onCreateExplorerFile = onCreateExplorerFile,
            onCreateExplorerFolder = onCreateExplorerFolder,
            onImportFileFromAndroid = onImportFileFromAndroid,
            onImportFolderFromAndroid = onImportFolderFromAndroid,
            onGoToFileQueryChange = onGoToFileQueryChange,
            onToggleIncludeIgnored = onToggleIncludeIgnored,
            onRenameExplorerEntry = onRenameExplorerEntry,
            onDuplicateExplorerEntry = onDuplicateExplorerEntry,
            onRequestDeleteExplorerEntry = onRequestDeleteExplorerEntry,
            onConfirmForceDirtyDelete = onConfirmForceDirtyDelete,
            onDismissDirtyDeletePrompt = onDismissDirtyDeletePrompt,
            onOpenInTerminalHere = onOpenInTerminalHere,
            onRevealInFileManager = onRevealInFileManager,
        )
        return
    }
    val activeTab = state.activeTab
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

    var editorRef by remember { mutableStateOf<CodeEditor?>(null) }
    var overflowMenuExpanded by remember { mutableStateOf(false) }
    var settingsDialogVisible by remember { mutableStateOf(false) }
    var confirmCloseDirtyTab by remember { mutableStateOf<EditorTabState?>(null) }

    var newFileParentDir by remember { mutableStateOf<String?>(null) }
    var newFolderParentDir by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<LinuxFileItem?>(null) }
    var deleteTarget by remember { mutableStateOf<LinuxFileItem?>(null) }

    val tabDisplayTitles = remember(state.tabs) {
        EditorExplorerEngine.computeTabDisplayTitles(state.tabs.map { it.relativePath })
    }

    // Re-check external disk changes when Editor returns to foreground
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

    // Apply Sora search highlighting whenever search bar, query, or options change.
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
            val opts = EditorSearcher.SearchOptions(
                !state.searchCaseSensitive,
                useRegex,
            )
            runCatching { editor.searcher.search(pattern, opts) }
        }
    }

    if (confirmCloseDirtyTab != null) {
        val tabToClose = confirmCloseDirtyTab!!
        AlertDialog(
            onDismissRequest = { confirmCloseDirtyTab = null },
            title = { Text("Unsaved changes") },
            text = { Text("\"${tabToClose.displayName}\" has unsaved edits. Close without saving?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmCloseDirtyTab = null
                        onCloseTab(tabToClose.id)
                    },
                ) { Text("Discard & Close", color = ErrorRed) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCloseDirtyTab = null }) { Text("Cancel") }
            },
        )
    }

    if (settingsDialogVisible) {
        EditorSettingsDialog(
            state = state,
            onSetTheme = onSetTheme,
            onSetFontFamily = onSetFontFamily,
            onAdjustFontSize = onAdjustFontSize,
            onSetTabWidth = onSetTabWidth,
            onToggleWordWrap = onToggleWordWrap,
            onToggleShowWhitespace = onToggleShowWhitespace,
            onToggleLineNumbers = onToggleLineNumbers,
            onDismiss = { settingsDialogVisible = false },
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
                TextButton(onClick = onDismissExplanation) { Text("Close") }
            },
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = true,
        drawerContent = {
            EditorExplorerDrawerSheet(
                activeProject = state.project,
                projects = projects,
                activeFileRelPath = activeTab?.relativePath,
                explorer = state.explorer,
                onSelectProject = { proj ->
                    coroutineScope.launch { drawerState.close() }
                    onSelectProject(proj)
                },
                onRefresh = onRefreshExplorer,
                onOpenFile = { relPath ->
                    coroutineScope.launch { drawerState.close() }
                    onOpenExplorerFile(relPath)
                },
                onToggleFolder = onToggleExplorerFolder,
                onRequestNewFile = { parentDir -> newFileParentDir = parentDir },
                onRequestNewFolder = { parentDir -> newFolderParentDir = parentDir },
                onImportFileFromAndroid = onImportFileFromAndroid,
                onImportFolderFromAndroid = onImportFolderFromAndroid,
                onGoToFileQueryChange = onGoToFileQueryChange,
                onToggleIncludeIgnored = onToggleIncludeIgnored,
                onRequestRename = { item -> renameTarget = item },
                onDuplicateEntry = onDuplicateExplorerEntry,
                onRequestDelete = { item -> deleteTarget = item },
                onCopyPath = { relPath ->
                    val prefix = state.project?.linuxGuestPath?.trimEnd('/') ?: ""
                    val fullPath = if (prefix.isNotEmpty()) "$prefix/$relPath" else relPath
                    clipboardManager.setText(AnnotatedString(fullPath))
                },
                onOpenInTerminalHere = { relDir ->
                    coroutineScope.launch { drawerState.close() }
                    onOpenInTerminalHere(relDir)
                },
                onRevealInFileManager = { relDir ->
                    coroutineScope.launch { drawerState.close() }
                    onRevealInFileManager(relDir)
                },
            )
        },
    ) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    windowInsets = ScaffoldDefaults.contentWindowInsets,
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("editor_back_button"),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = state.project?.name ?: "Code Editor",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (activeTab != null) {
                                    AntiGemLanguages.labelFor(activeTab.extension)
                                } else {
                                    "Sora 0.24.7 · TextMate IDE"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { coroutineScope.launch { drawerState.open() } },
                            modifier = Modifier.testTag("editor_explorer_button"),
                        ) {
                            Icon(Icons.Rounded.MenuOpen, contentDescription = "Project explorer drawer")
                        }
                        IconButton(
                            onClick = onSave,
                            enabled = activeTab != null && activeTab.isDirty && !activeTab.isLargeFileReadOnly,
                            modifier = Modifier.testTag("editor_save_button"),
                        ) {
                            Icon(
                                Icons.Rounded.Save,
                                contentDescription = "Save file",
                                tint = if (activeTab?.isDirty == true) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { overflowMenuExpanded = true },
                                modifier = Modifier.testTag("editor_overflow_button"),
                            ) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "More editor actions")
                            }
                            val canEditText = activeTab != null &&
                                activeTab.fileKind == EditorFileKind.TEXT &&
                                !activeTab.isLargeFileReadOnly
                            DropdownMenu(
                                expanded = overflowMenuExpanded,
                                onDismissRequest = { overflowMenuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Undo") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null) },
                                    enabled = canEditText,
                                    onClick = {
                                        overflowMenuExpanded = false
                                        runCatching { editorRef?.undo() }
                                    },
                                    modifier = Modifier.testTag("editor_undo_button"),
                                )
                                DropdownMenuItem(
                                    text = { Text("Redo") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = null) },
                                    enabled = canEditText,
                                    onClick = {
                                        overflowMenuExpanded = false
                                        runCatching { editorRef?.redo() }
                                    },
                                    modifier = Modifier.testTag("editor_redo_button"),
                                )
                                DropdownMenuItem(
                                    text = { Text("Find and replace") },
                                    leadingIcon = { Icon(Icons.Rounded.FindReplace, contentDescription = null) },
                                    enabled = activeTab != null && activeTab.fileKind == EditorFileKind.TEXT,
                                    onClick = {
                                        overflowMenuExpanded = false
                                        onToggleSearchBar()
                                    },
                                    modifier = Modifier.testTag("editor_search_toggle"),
                                )
                                HorizontalDivider()
                                Text(
                                    text = "AI actions",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .padding(start = 12.dp, top = 8.dp, bottom = 4.dp)
                                        .testTag("editor_ai_actions_button"),
                                )
                                EditorAiAction.entries.forEach { action ->
                                    DropdownMenuItem(
                                        text = { Text("AI ${action.label}") },
                                        leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
                                        enabled = canEditText && !state.isAiBusy,
                                        onClick = {
                                            overflowMenuExpanded = false
                                            onRunAiAction(action)
                                        },
                                        modifier = Modifier.testTag("editor_ai_${action.name.lowercase()}"),
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Editor settings") },
                                    leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                                    onClick = {
                                        overflowMenuExpanded = false
                                        settingsDialogVisible = true
                                    },
                                    modifier = Modifier.testTag("editor_settings_button"),
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            },
            bottomBar = {
                if (activeTab != null && activeTab.fileKind == EditorFileKind.TEXT && !activeTab.isLargeFileReadOnly) {
                    EditorSymbolBar(
                        tabWidth = state.tabWidth,
                        onInsertSymbol = { payload ->
                            runCatching { editorRef?.insertText(payload, payload.length) }
                        },
                    )
                }
            },
            modifier = Modifier.testTag("editor_screen"),
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    // The embedded terminal opens the IME when tapped. This screen uses edge-to-
                    // edge drawing and zero Scaffold content insets, so without consuming the IME
                    // inset the keyboard covers the entire bottom panel (making the terminal seem
                    // to disappear as soon as it receives focus).
                    .imePadding(),
            ) {
                if (state.isAiBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = state.aiStatusText.ifBlank { "Running OpenCode AI action…" },
                            style = MaterialTheme.typography.labelMedium,
                        )
                        TextButton(onClick = onCancelAiAction) { Text("Cancel") }
                    }
                }

                // Open file tabs (disambiguated sibling filenames)
                if (state.tabs.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        state.tabs.forEach { tab ->
                            val isSelected = tab.id == state.activeTabId
                            val labelTitle = tabDisplayTitles[tab.relativePath] ?: tab.displayName
                            Surface(
                                shape = MaterialTheme.shapes.extraSmall,
                                color = if (isSelected) MaterialTheme.colorScheme.surface else Color.Transparent,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                ),
                                modifier = Modifier
                                    .clickable { onSelectTab(tab.id) }
                                    .testTag("editor_tab_$labelTitle"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = (if (tab.isDirty) "• " else "") + labelTitle,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                        color = if (tab.externalChangeDetected) WarningAmber
                                        else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                    )
                                    IconButton(
                                        onClick = {
                                            if (tab.isDirty) confirmCloseDirtyTab = tab else onCloseTab(tab.id)
                                        },
                                        modifier = Modifier.size(24.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = "Close $labelTitle",
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Search & Replace Bar
                if (state.searchBarVisible && activeTab != null && activeTab.fileKind == EditorFileKind.TEXT) {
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

                // Banners
                if (activeTab?.externalChangeDetected == true) {
                    Surface(
                        color = WarningAmber.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("editor_external_conflict_banner"),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(
                                text = "${activeTab.displayName} changed on disk (agent or terminal). Unsaved edits were NOT overwritten.",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = WarningAmber,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = { onKeepLocalEdits(activeTab.id) },
                                    modifier = Modifier.testTag("conflict_keep_mine_button"),
                                ) { Text("Keep mine & Save") }
                                if (activeTab.externalDiskContent != null) {
                                    TextButton(
                                        onClick = { onInspectExternalDiff(activeTab.id) },
                                        modifier = Modifier.testTag("conflict_view_diff_button"),
                                    ) { Text("View diff") }
                                }
                                TextButton(
                                    onClick = { onReloadFromDisk(activeTab.id) },
                                    modifier = Modifier.testTag("conflict_reload_disk_button"),
                                ) { Text("Reload disk") }
                            }
                        }
                    }
                }

                if (activeTab?.fileKind == EditorFileKind.TEXT && activeTab.isLargeFileReadOnly) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("editor_large_file_banner"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Large file (${activeTab.totalFileBytes / 1024} KB) — bounded 128 KB read-only preview.",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { onForceLoadLargeFile(activeTab.relativePath) }) {
                                Text("Load full")
                            }
                        }
                    }
                }

                state.errorMessage?.let { err ->
                    Surface(
                        color = ErrorRed.copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(err, color = ErrorRed, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = onDismissBanner) { Text("Dismiss") }
                        }
                    }
                }

                state.statusBanner?.let { info ->
                    Surface(
                        color = SuccessGreen.copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(info, color = SuccessGreen, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = onDismissBanner) { Text("OK") }
                        }
                    }
                }

                // Main Content Area (Empty state / Image Preview / Binary Notice / Sora TextMate Editor)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    when {
                        activeTab == null -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Surface(
                                    shape = MaterialTheme.shapes.extraLarge,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(68.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Rounded.Code,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(32.dp),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    text = "No file open",
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Open the Project Explorer drawer or File Manager to edit files with Rosemoe Sora + TextMate.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.height(20.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(onClick = { coroutineScope.launch { drawerState.open() } }) {
                                        Icon(Icons.Rounded.MenuOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Explorer")
                                    }
                                    OutlinedButton(onClick = onOpenFiles) {
                                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Files")
                                    }
                                }
                            }
                        }
                        activeTab.fileKind == EditorFileKind.IMAGE -> {
                            EditorImagePreview(
                                tab = activeTab,
                                onRevealInFileManager = {
                                    val parent = activeTab.relativePath.substringBeforeLast('/', "")
                                    onRevealInFileManager(parent)
                                },
                            )
                        }
                        activeTab.fileKind == EditorFileKind.BINARY -> {
                            EditorBinaryFileView(
                                tab = activeTab,
                                onOpenInFileManager = {
                                    val parent = activeTab.relativePath.substringBeforeLast('/', "")
                                    onRevealInFileManager(parent)
                                },
                            )
                        }
                        else -> {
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
                                onTextChanged = { updatedText -> onContentEdited(activeTab.id, updatedText) },
                                onCursorChanged = onCursorPositionChanged,
                                onSearchStatsChanged = onSearchStatsChanged,
                                onPinchFontSizeChanged = onPinchFontSizeChanged,
                            )
                        }
                    }
                }

                // Compact IDE Status Strip (Cursor Ln/Col, Tab Width, Theme, File Path)
                if (activeTab != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = activeTab.relativePath,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            if (activeTab.fileKind == EditorFileKind.TEXT) {
                                Text(
                                    text = "Ln ${state.activeCursorLine}, Col ${state.activeCursorColumn} · ${state.tabWidth}sp · ${state.fontFamily.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
