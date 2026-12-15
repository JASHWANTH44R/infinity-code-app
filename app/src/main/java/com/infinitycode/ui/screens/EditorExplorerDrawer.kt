package com.infinitycode.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.engine.LinuxFileItem
import com.infinitycode.ui.theme.ErrorRed
import com.infinitycode.ui.theme.SuccessGreen
import com.infinitycode.ui.theme.WarningAmber
import com.infinitycode.viewmodel.EditorExplorerUiState

private sealed interface ExplorerTreeRow {
    data class Entry(
        val item: LinuxFileItem,
        val depth: Int,
        val isExpanded: Boolean,
        val isLoading: Boolean,
    ) : ExplorerTreeRow

    data class DirError(
        val relativeDir: String,
        val depth: Int,
        val message: String,
    ) : ExplorerTreeRow
}

@Composable
fun EditorExplorerDrawerSheet(
    activeProject: ProjectEntity?,
    projects: List<ProjectEntity>,
    activeFileRelPath: String?,
    explorer: EditorExplorerUiState,
    onSelectProject: (ProjectEntity) -> Unit,
    onRefresh: () -> Unit,
    onOpenFile: (String) -> Unit,
    onToggleFolder: (String) -> Unit,
    onRequestNewFile: (String) -> Unit,
    onRequestNewFolder: (String) -> Unit,
    onImportFileFromAndroid: () -> Unit,
    onImportFolderFromAndroid: () -> Unit,
    onGoToFileQueryChange: (String) -> Unit,
    onToggleIncludeIgnored: () -> Unit,
    onRequestRename: (LinuxFileItem) -> Unit,
    onDuplicateEntry: (String) -> Unit,
    onRequestDelete: (LinuxFileItem) -> Unit,
    onCopyPath: (String) -> Unit,
    onOpenInTerminalHere: (String) -> Unit,
    onRevealInFileManager: (String) -> Unit,
) {
    var projectMenuExpanded by remember { mutableStateOf(false) }
    var importMenuExpanded by remember { mutableStateOf(false) }

    val flattenedTree = remember(
        explorer.childrenByDir,
        explorer.expandedDirs,
        explorer.loadingDirs,
        explorer.dirErrors,
    ) {
        buildList {
            fun appendDir(relDir: String, depth: Int) {
                val err = explorer.dirErrors[relDir]
                if (err != null && relDir.isNotEmpty()) {
                    add(ExplorerTreeRow.DirError(relDir, depth, err))
                    return
                }
                val children = explorer.childrenByDir[relDir].orEmpty()
                for (item in children) {
                    val expanded = item.isDirectory && item.relativePath in explorer.expandedDirs
                    val loading = item.isDirectory && item.relativePath in explorer.loadingDirs
                    add(ExplorerTreeRow.Entry(item, depth, expanded, loading))
                    if (expanded) {
                        appendDir(item.relativePath, depth + 1)
                    }
                }
            }
            appendDir("", 0)
        }
    }

    ModalDrawerSheet(
        modifier = Modifier
            .fillMaxHeight()
            .width(316.dp)
            .testTag("editor_explorer_drawer"),
        drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                // Drawer is full-height edge-to-edge: keep its header below the status bar.
                .windowInsetsPadding(WindowInsets.systemBars),
        ) {
            // Project Header + Switcher
            Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Surface(
                    onClick = { if (projects.isNotEmpty()) projectMenuExpanded = true },
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeProject?.name ?: "No active project",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = activeProject?.linuxGuestPath ?: "Create or select a project",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (projects.size > 1) {
                            Icon(Icons.Rounded.ArrowDropDown, contentDescription = "Switch project")
                        }
                    }
                }
                DropdownMenu(
                    expanded = projectMenuExpanded,
                    onDismissRequest = { projectMenuExpanded = false },
                ) {
                    projects.forEach { proj ->
                        DropdownMenuItem(
                            text = { Text(proj.name) },
                            onClick = {
                                projectMenuExpanded = false
                                onSelectProject(proj)
                            },
                        )
                    }
                }
            }

            // Action Toolbar: New file, New folder, Refresh, Import
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row {
                    IconButton(
                        onClick = { onRequestNewFile(explorer.selectedFolderRelPath) },
                        enabled = activeProject != null,
                        modifier = Modifier.testTag("explorer_new_file_button"),
                    ) {
                        Icon(Icons.Rounded.NoteAdd, contentDescription = "New file")
                    }
                    IconButton(
                        onClick = { onRequestNewFolder(explorer.selectedFolderRelPath) },
                        enabled = activeProject != null,
                        modifier = Modifier.testTag("explorer_new_folder_button"),
                    ) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = "New folder")
                    }
                    IconButton(
                        onClick = onRefresh,
                        enabled = activeProject != null,
                        modifier = Modifier.testTag("explorer_refresh_button"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh project tree")
                    }
                }
                Box {
                    IconButton(
                        onClick = { importMenuExpanded = true },
                        enabled = activeProject != null,
                        modifier = Modifier.testTag("explorer_import_button"),
                    ) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = "Import from Android")
                    }
                    DropdownMenu(
                        expanded = importMenuExpanded,
                        onDismissRequest = { importMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Import File from Android") },
                            onClick = {
                                importMenuExpanded = false
                                onImportFileFromAndroid()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Import Folder from Android") },
                            onClick = {
                                importMenuExpanded = false
                                onImportFolderFromAndroid()
                            },
                        )
                    }
                }
            }

            // Go to File Search + Ignored Toggle
            OutlinedTextField(
                value = explorer.goToFileQuery,
                onValueChange = onGoToFileQueryChange,
                placeholder = { Text("Go to file…") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("explorer_goto_file_input"),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (explorer.goToFileQuery.isNotBlank()) "Search results" else "Project files",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilterChip(
                    selected = explorer.goToFileIncludeIgnored,
                    onClick = onToggleIncludeIgnored,
                    label = { Text("Ignored", style = MaterialTheme.typography.labelSmall) },
                )
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                if (explorer.goToFileQuery.isNotBlank()) {
                    if (explorer.isSearchingFiles) {
                        item {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text("Searching project files…", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    } else if (explorer.goToFileResults.isEmpty()) {
                        item {
                            Text(
                                text = "No matching files for \"${explorer.goToFileQuery}\".",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    } else {
                        items(explorer.goToFileResults, key = { "fuzzy:${it.relativePath}" }) { hit ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenFile(hit.relativePath) }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Rounded.FileOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = hit.name,
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = hit.relativePath,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    if (explorer.recentFiles.isNotEmpty()) {
                        item {
                            Text(
                                text = "Recent Files",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                        items(explorer.recentFiles.take(5), key = { "recent:$it" }) { recentRel ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenFile(recentRel) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Rounded.History,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = recentRel,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        item { HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp)) }
                    }

                    when {
                        explorer.isLoadingRoot -> {
                            item {
                                Row(
                                    modifier = Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Text("Loading project files…", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        explorer.rootError != null -> {
                            item {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = explorer.rootError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ErrorRed,
                                    )
                                    OutlinedButton(onClick = onRefresh) {
                                        Text("Retry")
                                    }
                                }
                            }
                        }
                        flattenedTree.isEmpty() -> {
                            item {
                                Text(
                                    text = "This project folder is empty. Tap + above to create a file or folder.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                        else -> {
                            items(flattenedTree, key = { row ->
                                when (row) {
                                    is ExplorerTreeRow.Entry -> "entry:${row.item.relativePath}:${row.item.isDirectory}"
                                    is ExplorerTreeRow.DirError -> "err:${row.relativeDir}"
                                }
                            }) { row ->
                                when (row) {
                                    is ExplorerTreeRow.DirError -> {
                                        Text(
                                            text = row.message,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ErrorRed,
                                            modifier = Modifier.padding(
                                                start = (16 + row.depth * 14).dp,
                                                end = 12.dp,
                                                top = 4.dp,
                                                bottom = 4.dp,
                                            ),
                                        )
                                    }
                                    is ExplorerTreeRow.Entry -> {
                                        ExplorerFileTreeRow(
                                            item = row.item,
                                            depth = row.depth,
                                            isExpanded = row.isExpanded,
                                            isLoading = row.isLoading,
                                            isActive = row.item.relativePath == activeFileRelPath,
                                            gitBadge = explorer.gitStatusByPath[row.item.relativePath],
                                            onClick = {
                                                if (row.item.isEscapingSymlink) return@ExplorerFileTreeRow
                                                if (row.item.isDirectory) {
                                                    onToggleFolder(row.item.relativePath)
                                                } else {
                                                    onOpenFile(row.item.relativePath)
                                                }
                                            },
                                            onNewFileHere = { onRequestNewFile(row.item.relativePath) },
                                            onNewFolderHere = { onRequestNewFolder(row.item.relativePath) },
                                            onRename = { onRequestRename(row.item) },
                                            onDuplicate = { onDuplicateEntry(row.item.relativePath) },
                                            onDelete = { onRequestDelete(row.item) },
                                            onCopyPath = { onCopyPath(row.item.relativePath) },
                                            onOpenInTerminalHere = {
                                                val targetDir = if (row.item.isDirectory) {
                                                    row.item.relativePath
                                                } else {
                                                    row.item.relativePath.substringBeforeLast('/', "")
                                                }
                                                onOpenInTerminalHere(targetDir)
                                            },
                                            onRevealInFileManager = {
                                                val targetDir = if (row.item.isDirectory) {
                                                    row.item.relativePath
                                                } else {
                                                    row.item.relativePath.substringBeforeLast('/', "")
                                                }
                                                onRevealInFileManager(targetDir)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExplorerFileTreeRow(
    item: LinuxFileItem,
    depth: Int,
    isExpanded: Boolean,
    isLoading: Boolean,
    isActive: Boolean,
    gitBadge: String?,
    onClick: () -> Unit,
    onNewFileHere: () -> Unit,
    onNewFolderHere: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onCopyPath: () -> Unit,
    onOpenInTerminalHere: () -> Unit,
    onRevealInFileManager: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MaterialTheme.colorScheme.surface.copy(alpha = 0f)
            )
            .combinedClickable(
                enabled = !item.isEscapingSymlink,
                onClick = onClick,
                onLongClick = { menuExpanded = true },
            )
            .padding(start = (8 + depth * 14).dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (item.isDirectory) {
            if (isLoading) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 1.5.dp)
            } else {
                Icon(
                    imageVector = if (isExpanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (isExpanded) Icons.Rounded.FolderOpen else Icons.Rounded.Folder,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        } else {
            Spacer(Modifier.width(20.dp))
            Icon(
                imageVector = if (item.isSymlink) Icons.Rounded.Link else Icons.AutoMirrored.Rounded.InsertDriveFile,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (item.isEscapingSymlink) ErrorRed else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.width(6.dp))
        Text(
            text = if (item.isEscapingSymlink) "${item.name} (blocked symlink)" else item.name,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (item.isEscapingSymlink) ErrorRed else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        if (!gitBadge.isNullOrBlank()) {
            val badgeColor = when (gitBadge) {
                "M" -> WarningAmber
                "A", "U" -> SuccessGreen
                else -> ErrorRed
            }
            Text(
                text = gitBadge,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                ),
                color = badgeColor,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        if (!item.isEscapingSymlink) {
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                    Icon(
                        Icons.Rounded.MoreVert,
                        contentDescription = "Actions for ${item.name}",
                        modifier = Modifier.size(16.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    if (item.isDirectory) {
                        DropdownMenuItem(
                            text = { Text("New File Here") },
                            onClick = {
                                menuExpanded = false
                                onNewFileHere()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("New Folder Here") },
                            onClick = {
                                menuExpanded = false
                                onNewFolderHere()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        onClick = {
                            menuExpanded = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicate") },
                        onClick = {
                            menuExpanded = false
                            onDuplicate()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Copy Path") },
                        onClick = {
                            menuExpanded = false
                            onCopyPath()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Open in Terminal Here") },
                        onClick = {
                            menuExpanded = false
                            onOpenInTerminalHere()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Reveal in File Manager") },
                        onClick = {
                            menuExpanded = false
                            onRevealInFileManager()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = ErrorRed) },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}
