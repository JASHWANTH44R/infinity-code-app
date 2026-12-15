package com.infinitycode.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infinitycode.engine.AndroidDocItem
import com.infinitycode.engine.FileManagerTab
import com.infinitycode.engine.LinuxFileItem
import com.infinitycode.model.ApprovedAndroidFolder
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.JetBrainsMonoFamily
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.FileManagerUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileManagerScreen(
    uiState: FileManagerUiState,
    onBack: () -> Unit,
    onSelectTab: (FileManagerTab) -> Unit,
    onToggleShowHidden: () -> Unit,
    onSearchChange: (String) -> Unit,
    onToggleSearchContents: () -> Unit,
    onDismissBanner: () -> Unit,
    onClosePreview: () -> Unit,
    // Linux callbacks
    onOpenLinuxDir: (String) -> Unit,
    onNavigateLinuxUp: () -> Unit,
    onPreviewLinuxFile: (String) -> Unit,
    onOpenLinuxInEditor: (String) -> Unit,
    onCreateLinuxEntry: (String, Boolean) -> Unit,
    onRenameLinuxEntry: (String, String) -> Unit,
    onCopyOrMoveLinux: (String, String, Boolean) -> Unit,
    onDeleteLinuxEntry: (String) -> Unit,
    onExportLinuxToAndroid: (LinuxFileItem, Uri?) -> Unit,
    // Android SAF callbacks
    onApproveAndroidFolder: (Uri) -> Unit,
    onSelectAndroidRoot: (ApprovedAndroidFolder) -> Unit,
    onNavigateAndroidInto: (AndroidDocItem) -> Unit,
    onNavigateAndroidUp: () -> Unit,
    onCreateAndroidEntry: (String, Boolean) -> Unit,
    onRenameAndroidEntry: (String, String) -> Unit,
    onDeleteAndroidEntry: (String) -> Unit,
    onCopyAndroidToLinux: (AndroidDocItem) -> Unit,
) {
    var createDialogIsDir by remember { mutableStateOf<Boolean?>(null) }
    var renameLinuxTarget by remember { mutableStateOf<LinuxFileItem?>(null) }
    var deleteLinuxTarget by remember { mutableStateOf<LinuxFileItem?>(null) }
    var transferLinuxTarget by remember { mutableStateOf<Pair<LinuxFileItem, Boolean>?>(null) }
    var renameAndroidTarget by remember { mutableStateOf<AndroidDocItem?>(null) }
    var deleteAndroidTarget by remember { mutableStateOf<AndroidDocItem?>(null) }
    var pendingExportLinuxItem by remember { mutableStateOf<LinuxFileItem?>(null) }

    val approveFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) onApproveAndroidFolder(uri)
    }

    val pickExportFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        val item = pendingExportLinuxItem
        pendingExportLinuxItem = null
        if (uri != null && item != null) {
            onExportLinuxToAndroid(item, uri)
        }
    }

    createDialogIsDir?.let { isDir ->
        SingleInputDialog(
            title = if (isDir) "New folder" else "New file",
            label = if (isDir) "Folder name" else "File name",
            initialValue = "",
            onDismiss = { createDialogIsDir = null },
            onConfirm = { name ->
                if (uiState.activeTab == FileManagerTab.LINUX_PROJECT) {
                    onCreateLinuxEntry(name, isDir)
                } else {
                    onCreateAndroidEntry(name, isDir)
                }
                createDialogIsDir = null
            },
        )
    }

    renameLinuxTarget?.let { item ->
        SingleInputDialog(
            title = "Rename ${item.name}",
            label = "New name",
            initialValue = item.name,
            onDismiss = { renameLinuxTarget = null },
            onConfirm = { newName ->
                onRenameLinuxEntry(item.relativePath, newName)
                renameLinuxTarget = null
            },
        )
    }

    renameAndroidTarget?.let { item ->
        SingleInputDialog(
            title = "Rename ${item.name}",
            label = "New name",
            initialValue = item.name,
            onDismiss = { renameAndroidTarget = null },
            onConfirm = { newName ->
                onRenameAndroidEntry(item.uriString, newName)
                renameAndroidTarget = null
            },
        )
    }

    transferLinuxTarget?.let { (item, isMove) ->
        SingleInputDialog(
            title = if (isMove) "Move ${item.name}" else "Copy ${item.name}",
            label = "Destination folder inside project (blank = root)",
            initialValue = uiState.linuxRelativeDir,
            allowEmpty = true,
            onDismiss = { transferLinuxTarget = null },
            onConfirm = { dest ->
                onCopyOrMoveLinux(item.relativePath, dest.trim(), isMove)
                transferLinuxTarget = null
            },
        )
    }

    deleteLinuxTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteLinuxTarget = null },
            title = { Text("Delete ${item.name}?") },
            text = { Text("This permanently deletes '${item.relativePath}' from the Linux project.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteLinuxEntry(item.relativePath)
                        deleteLinuxTarget = null
                    },
                    modifier = Modifier.testTag("confirm_delete_file_button"),
                ) { Text("Delete", color = ErrorRed) }
            },
            dismissButton = { TextButton(onClick = { deleteLinuxTarget = null }) { Text("Cancel") } },
        )
    }

    deleteAndroidTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteAndroidTarget = null },
            title = { Text("Delete ${item.name}?") },
            text = { Text("This deletes '${item.name}' from the approved Android folder.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteAndroidEntry(item.uriString)
                        deleteAndroidTarget = null
                    },
                ) { Text("Delete", color = ErrorRed) }
            },
            dismissButton = { TextButton(onClick = { deleteAndroidTarget = null }) { Text("Cancel") } },
        )
    }

    uiState.preview?.let { prev ->
        AlertDialog(
            onDismissRequest = onClosePreview,
            title = { Text(prev.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    prev.warning?.let { warn ->
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                text = warn,
                                style = MaterialTheme.typography.labelSmall,
                                color = WarningAmber,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                    if (!prev.isBinary) {
                        Text(
                            text = prev.previewText.ifEmpty { "(Empty file)" },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                        )
                    }
                }
            },
            confirmButton = {
                val linuxPath = uiState.previewLinuxRelativePath
                if (linuxPath != null && !prev.isBinary) {
                    TextButton(
                        onClick = {
                            onClosePreview()
                            onOpenLinuxInEditor(linuxPath)
                        },
                    ) { Text("Open in Editor") }
                }
                TextButton(onClick = onClosePreview) { Text("Close") }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("File Manager", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = uiState.project?.let { "${it.name} · ${it.linuxGuestPath}" }
                                ?: "No active Linux project",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("file_manager_back_button"),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = onToggleShowHidden,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("file_manager_hidden_toggle"),
                    ) {
                        Icon(
                            imageVector = if (uiState.showHidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                            contentDescription = if (uiState.showHidden) "Hide hidden files" else "Show hidden files",
                        )
                    }
                    IconButton(
                        onClick = { createDialogIsDir = false },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("file_manager_new_file_button"),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "New file")
                    }
                    IconButton(
                        onClick = { createDialogIsDir = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("file_manager_new_folder_button"),
                    ) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = "New folder")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxSize(),
            ) {
                // Explicit Two Tabs: Linux Project vs Android Folders (SAF)
                TabRow(selectedTabIndex = uiState.activeTab.ordinal) {
                    FileManagerTab.entries.forEach { tab ->
                        Tab(
                            selected = uiState.activeTab == tab,
                            onClick = { onSelectTab(tab) },
                            text = { Text(tab.label) },
                            modifier = Modifier.testTag("file_manager_tab_${tab.name.lowercase()}"),
                        )
                    }
                }

                if (uiState.isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Explicit Bridge explanation banner
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.SwapHoriz, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            val freeNote = uiState.freeStorageMb?.let { " · $it MB free" }.orEmpty()
                            Text(
                                text = "Android SAF and Linux rootfs are isolated. Use Copy to Linux / Export to Android to bridge files explicitly$freeNote.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }

                    uiState.errorMessage?.let { err ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("file_manager_error_banner"),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.ErrorOutline, contentDescription = "Error", tint = ErrorRed, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(err, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                IconButton(onClick = onDismissBanner) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                                }
                            }
                        }
                    } ?: uiState.statusMessage?.let { msg ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = SuccessGreen, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                IconButton(onClick = onDismissBanner) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                                }
                            }
                        }
                    }

                    // Search names + contents row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = uiState.searchQuery,
                            onValueChange = onSearchChange,
                            placeholder = {
                                Text(
                                    text = if (uiState.searchContents) "Search names & contents" else "Search file names",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            trailingIcon = {
                                if (uiState.searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { onSearchChange("") }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                                    }
                                }
                            },
                            singleLine = true,
                            shape = MaterialTheme.shapes.medium,
                            textStyle = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("file_manager_search_input"),
                        )
                        FilterChip(
                            selected = uiState.searchContents,
                            onClick = onToggleSearchContents,
                            label = { Text("Contents", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("file_manager_search_contents_chip"),
                        )
                    }

                    if (uiState.activeTab == FileManagerTab.LINUX_PROJECT) {
                        LinuxProjectFilesPane(
                            uiState = uiState,
                            onNavigateUp = onNavigateLinuxUp,
                            onOpenDir = onOpenLinuxDir,
                            onPreview = onPreviewLinuxFile,
                            onOpenInEditor = onOpenLinuxInEditor,
                            onRename = { renameLinuxTarget = it },
                            onCopy = { transferLinuxTarget = it to false },
                            onMove = { transferLinuxTarget = it to true },
                            onExportToAndroid = { item ->
                                if (uiState.activeAndroidRoot != null) {
                                    onExportLinuxToAndroid(item, null)
                                } else {
                                    pendingExportLinuxItem = item
                                    pickExportFolderLauncher.launch(null)
                                }
                            },
                            onDelete = { deleteLinuxTarget = it },
                        )
                    } else {
                        AndroidSafFilesPane(
                            uiState = uiState,
                            onApproveFolder = { approveFolderLauncher.launch(null) },
                            onSelectRoot = onSelectAndroidRoot,
                            onNavigateUp = onNavigateAndroidUp,
                            onOpenDoc = onNavigateAndroidInto,
                            onCopyToLinux = onCopyAndroidToLinux,
                            onRename = { renameAndroidTarget = it },
                            onDelete = { deleteAndroidTarget = it },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinuxProjectFilesPane(
    uiState: FileManagerUiState,
    onNavigateUp: () -> Unit,
    onOpenDir: (String) -> Unit,
    onPreview: (String) -> Unit,
    onOpenInEditor: (String) -> Unit,
    onRename: (LinuxFileItem) -> Unit,
    onCopy: (LinuxFileItem) -> Unit,
    onMove: (LinuxFileItem) -> Unit,
    onExportToAndroid: (LinuxFileItem) -> Unit,
    onDelete: (LinuxFileItem) -> Unit,
) {
    if (uiState.project == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "Create or select a project in the Projects tab first.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "/${uiState.linuxRelativeDir}",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = JetBrainsMonoFamily),
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (uiState.linuxRelativeDir.isNotEmpty()) {
            TextButton(onClick = onNavigateUp) { Text("Up ..") }
        }
    }

    if (uiState.linuxItems.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.FolderOpen,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp),
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = if (uiState.searchQuery.isNotBlank()) "No matching files." else "Empty folder.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("linux_files_list"),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(uiState.linuxItems, key = { it.absolutePath }) { item ->
                var menuOpen by remember { mutableStateOf(false) }
                Surface(
                    onClick = {
                        when {
                            item.isEscapingSymlink -> Unit
                            item.isDirectory -> onOpenDir(item.relativePath)
                            else -> onOpenInEditor(item.relativePath)
                        }
                    },
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("linux_file_row_${item.name}"),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = when {
                                item.isSymlink -> Icons.Rounded.Link
                                item.isDirectory -> Icons.Rounded.Folder
                                else -> Icons.Rounded.Description
                            },
                            contentDescription = null,
                            tint = when {
                                item.isEscapingSymlink -> ErrorRed
                                item.isDirectory -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = buildString {
                                if (item.isSymlink) {
                                    append("-> ${item.symlinkTarget ?: "?"}")
                                    if (item.isEscapingSymlink) append(" (Blocked: outside root)")
                                } else if (item.isDirectory) {
                                    append("Folder")
                                } else {
                                    append("${item.sizeBytes} B")
                                    if (item.isLargeFile) append(" · Large")
                                }
                                if (!item.isReadable) append(" · Unreadable")
                            }
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (item.isEscapingSymlink || !item.isReadable) WarningAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            item.matchedContentLine?.let { matchLine ->
                                Text(
                                    text = matchLine,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Box {
                            IconButton(
                                onClick = { menuOpen = true },
                                modifier = Modifier.minimumInteractiveComponentSize(),
                            ) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Actions for ${item.name}")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (!item.isDirectory && !item.isEscapingSymlink) {
                                    DropdownMenuItem(
                                        text = { Text("Open in Editor") },
                                        leadingIcon = { Icon(Icons.Rounded.Code, contentDescription = null) },
                                        onClick = { menuOpen = false; onOpenInEditor(item.relativePath) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Text preview") },
                                        leadingIcon = { Icon(Icons.Rounded.Description, contentDescription = null) },
                                        onClick = { menuOpen = false; onPreview(item.relativePath) },
                                    )
                                }
                                if (!item.isEscapingSymlink) {
                                    DropdownMenuItem(
                                        text = { Text("Export to Android folder") },
                                        leadingIcon = { Icon(Icons.Rounded.SwapHoriz, contentDescription = null) },
                                        onClick = { menuOpen = false; onExportToAndroid(item) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Rename") },
                                        leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                        onClick = { menuOpen = false; onRename(item) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Copy") },
                                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                                        onClick = { menuOpen = false; onCopy(item) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Move") },
                                        leadingIcon = { Icon(Icons.Rounded.DriveFileMove, contentDescription = null) },
                                        onClick = { menuOpen = false; onMove(item) },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Delete", color = ErrorRed) },
                                    leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = ErrorRed) },
                                    onClick = { menuOpen = false; onDelete(item) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AndroidSafFilesPane(
    uiState: FileManagerUiState,
    onApproveFolder: () -> Unit,
    onSelectRoot: (ApprovedAndroidFolder) -> Unit,
    onNavigateUp: () -> Unit,
    onOpenDoc: (AndroidDocItem) -> Unit,
    onCopyToLinux: (AndroidDocItem) -> Unit,
    onRename: (AndroidDocItem) -> Unit,
    onDelete: (AndroidDocItem) -> Unit,
) {
    // Wrapping row: on narrow screens the folder chips move to a second line
    // instead of being clipped off the right edge.
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = onApproveFolder,
            modifier = Modifier.testTag("saf_approve_folder_button"),
        ) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Approve Android folder", maxLines = 1, softWrap = false)
        }
        uiState.approvedFolders.forEach { folder ->
            FilterChip(
                selected = uiState.activeAndroidRoot?.uri == folder.uri,
                onClick = { onSelectRoot(folder) },
                label = {
                    Text(
                        text = folder.label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }

    if (uiState.approvedFolders.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(24.dp),
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(40.dp))
                Text("No Android folders approved yet", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Grant access to a folder using Android's Storage Access Framework to browse and copy files into your Linux project.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onApproveFolder) { Text("Approve folder") }
            }
        }
        return
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = uiState.androidBreadcrumbs.joinToString(" / ") { it.second },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (uiState.androidBreadcrumbs.size > 1) {
            TextButton(onClick = onNavigateUp) { Text("Up ..") }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("android_saf_files_list"),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(uiState.androidItems, key = { it.uriString }) { doc ->
            var menuOpen by remember { mutableStateOf(false) }
            Surface(
                onClick = { onOpenDoc(doc) },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (doc.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Description,
                        contentDescription = null,
                        tint = if (doc.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(doc.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = if (doc.isDirectory) "Android folder" else "${doc.sizeBytes} B" + if (doc.isLargeFile) " · Large" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (doc.isLargeFile) WarningAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        doc.matchedContentLine?.let { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "Actions for ${doc.name}")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Copy to Linux Project") },
                                leadingIcon = { Icon(Icons.Rounded.SwapHoriz, contentDescription = null) },
                                onClick = { menuOpen = false; onCopyToLinux(doc) },
                            )
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                onClick = { menuOpen = false; onRename(doc) },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete", color = ErrorRed) },
                                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = ErrorRed) },
                                onClick = { menuOpen = false; onDelete(doc) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SingleInputDialog(
    title: String,
    label: String,
    initialValue: String,
    allowEmpty: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember(initialValue) { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(value) },
                enabled = allowEmpty || value.trim().isNotEmpty(),
            ) { Text("Confirm") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
